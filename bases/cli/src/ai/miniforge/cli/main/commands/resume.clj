;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.cli.main.commands.resume
  "CLI adapter for workflow resume.

   Domain logic lives in the `workflow-resume` component — this
  namespace is the thin CLI shell: parses args, wires runtime
   (event-stream, supervisory, LLM client), prints progress, invokes
   `run-pipeline` on the trimmed workflow.

   Exposed both as `mf resume <id>` (first-class subcommand) and
   — for backward compatibility — via the `--resume <id>` flag on
   `mf run`."
  (:require
   [ai.miniforge.agent-runtime.interface :as agent-runtime]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.commands.resume-anomaly :as resume-anomaly]
   [ai.miniforge.cli.main.display.classified-error :as classified-error]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-selection-config :as selection-config]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.worktree :as worktree]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.fsm.interface :as fsm]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.tenancy.interface :as tenancy]
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.workflow.interface :as workflow]
   [ai.miniforge.workflow-resume.interface :as wr]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

;; Events dir (module-level for test redef-ability)
(def ^{:stratum 0} events-dir
  (app-config/events-dir))

(def ^{:stratum 0} load-workflow
  "Workflow loader dependency, exposed as a var so tests can rebind the
   CLI boundary without dynamic namespace resolution."
  workflow/load-workflow)

(def ^{:stratum 0} run-pipeline
  "Workflow runner dependency, exposed as a var so tests can rebind the
   CLI boundary without dynamic namespace resolution."
  workflow/run-pipeline)

;; Status semantics
(def ^{:stratum 0} terminal-statuses
  "Workflow execution statuses that mean the run has actually finished —
   either successfully or definitively failed. Anything outside this set
   (`:running`, `:pending`, `:paused`, nil) means the runner returned
   without advancing the FSM to a terminal state, which is the silent
   fast-fail blocker filed as work/done/workflow-resume-status-handling.spec.edn."
  #{:completed :completed-with-warnings :failed :aborted :cancelled})

(defn- ^{:stratum 0} pr-creation-disabled?
  "True when the resumed run opens no PRs: the machine snapshot of the run
   as RECORDED says it opened none, or OPTS carry `--no-pr`. Read from
   RECORDED because a rewind drops the snapshot before the pipeline runs."
  [recorded opts]
  (or (false? (get-in recorded [:machine-snapshot :execution/create-pr?]))
      (true? (:no-pr opts))))

(defn- ^{:stratum 0} resume-phase
  "The phase a resume starts at, printed in `Resuming from phase: X` and
   named in its `:resume-from` facts: the FSM machine snapshot's
   recorded `:execution/current-phase`, where the run parked, else the
   first remaining-pipeline phase (a snapshot-less or failed-checkpoint
   resume). nil when neither names one."
  [machine-snapshot remaining-pipeline]
  (or (when machine-snapshot (:execution/current-phase machine-snapshot))
      (:phase (first remaining-pipeline))))

(defn- ^{:stratum 0} skipped-phases
  "The phases of `pipeline` before `phase`, in pipeline order; [] when
   `phase` is not one of them. A pipeline may name a phase twice, so the
   entry is the one `machine-snapshot` recorded (`:execution/phase-index`)
   when that is `phase`, else the first."
  [machine-snapshot pipeline phase]
  (let [phases   (mapv :phase pipeline)
        recorded (:execution/phase-index machine-snapshot)
        index    (if (and recorded (= phase (get phases recorded)))
                   recorded
                   (.indexOf ^java.util.List phases phase))]
    (if (neg? index) [] (subvec phases 0 index))))

(defn- ^{:stratum 0} phase-label
  "`phase` as a resume's messages print it, with its namespace, as the
   run's events name it; the unknown placeholder for nil."
  [phase]
  (if phase (str (symbol phase)) (messages/t :cp/unknown-fallback)))

(defn- ^{:stratum 0} resumed-from-state
  "The FSM state a resume continues from: the machine snapshot's state
   keyword, else :checkpointed (no snapshot to continue, as after a rewind
   or a failed run: the run continues from checkpointed phase results)."
  [machine-snapshot]
  (or (some-> machine-snapshot :execution/fsm-state fsm/current-state)
      :checkpointed))

(defn- ^{:stratum 0} recorded-phase?
  "True when the run recorded `phase`: completed it, has a result for it,
   or its FSM snapshot parked on it."
  [reconstructed phase]
  (or (boolean (some #{phase} (:completed-phases reconstructed)))
      (boolean (some #{phase} (get-in reconstructed [:checkpoint-manifest :workflow/phases-completed])))
      (contains? (:phase-results reconstructed) phase)
      (= phase (get-in reconstructed [:machine-snapshot :execution/current-phase]))))

(defn- ^{:stratum 0} rewind-to-phase
  "`--from-phase`: the same rewind the operator's `:retry-from-phase` plan
   describes, to a phase `p`. Only `kept`, the completed phases before
   `p`, stay completed, so `p` and everything after it run again, from
   those phases' state.

   The FSM snapshot is dropped: it is parked after `p`, and restoring it
   would ignore the rewind. What the re-run keeps of it is the run's
   input and acting authority; the runner starts a fresh machine at `p`
   holding only the kept phases' results.

   The old run's DAG work is dropped too. It is only ever consumed when
   the plan phase runs and executes its DAG: after a rewind to the plan
   (or earlier) it would skip the re-planned tasks that share an id,
   and after a rewind past it the DAG does not run again.

   The workspace restored is the latest of `checkpoints` (the run's
   persisted workspaces) made by a phase that stays completed — never
   one made by `p` or later, which would start the re-run on its own
   output. With none, the run starts from a fresh workspace: the only
   recorded states are after the rewind point, and before the first
   phase there is nothing else to restore."
  [reconstructed kept checkpoints]
  (let [workspace (last (filter (comp (set kept) :phase) checkpoints))
        {:execution/keys [input acting]} (:machine-snapshot reconstructed)]
    (-> reconstructed
        (dissoc :machine-snapshot)
        (assoc :completed? false
               :completed-phases kept
               :phase-results (select-keys (:phase-results reconstructed) kept)
               :completed-dag-tasks #{}
               :completed-dag-artifacts []
               :workspace-checkpoint workspace)
        (cond-> input (assoc :input input)
                acting (assoc :acting acting)))))

(defn- ^{:stratum 0} inherited-workspaces
  "The workspace checkpoints a new attempt carries over from the run it
   resumes: all of them, or on a rewind those of the phases it keeps."
  [checkpoints from-phase kept]
  (cond->> checkpoints from-phase (filter (comp (set kept) :phase))))

(defn- ^{:stratum 0} uuid-option
  "The UUID an option names, nil when it is absent; refused when present
   but not a UUID."
  [flag value]
  (let [parsed (some-> value str parse-uuid)]
    (if (and value (nil? parsed))
      (response/throw-anomaly! :anomalies/incorrect
                               (messages/t :resume/not-a-uuid {:flag flag :value value})
                               {:flag flag})
      parsed)))

(defn- ^{:stratum 0} run-recorded?
  "True when `id` has a run directory under `events-dir`: archived, live
   or legacy. Whether its event files parse does not matter; the reader
   drops the ones that do not, but the run is there."
  [events-dir id]
  (some? (es/workflow-events-dir events-dir (str id))))

(defn- ^{:stratum 0} resumable-in-place?
  "True only when a run resumed under `id` writes its events where readers
   of `id` look, and they stay there: its run directory is under live/,
   its events read completely (none unreadable, the run found), its newest
   lifecycle event does not end it (completed, failed or cancelled), and
   it is still under live/ after the read. Anything else, a missing run
   directory included, is a new attempt under a fresh id. An archived
   run's readers keep reading the archive, a legacy run's are pointed away
   from its own events by a new live directory, and a run that ended is
   archived by the event cleanup once idle, possibly while it is being
   resumed; an archive during the read shows up as an incomplete scan or
   a moved directory."
  [events-dir id]
  (let [id     (str id)
        live   (es/workflow-dir events-dir id)
        live?  #(= live (es/workflow-events-dir events-dir id))
        events (when (live?) (es/read-workflow-events-by-id events-dir id))]
    (boolean
     (and (some? events)
          (empty? (:event-stream/unreadable-files (meta events)))
          (not (#{:workflow/completed :workflow/failed :workflow/cancelled}
                (->> events
                     (filter (comp #{:workflow/started :workflow/resumed :workflow/completed
                                     :workflow/failed :workflow/cancelled}
                                   :event/type))
                     ;; Not file order: same-second legacy names sort by
                     ;; their uuid suffix.
                     (sort-by es/event-order-key)
                     last
                     :event/type)))
          (live?)))))

(defn- ^{:stratum 0} checkpointed?
  "True when anything is stored under `run-id`'s checkpoint directory. Not
   the loader: it answers nil for phase checkpoints written before the
   snapshot and for files it cannot read, and an attempt run under that
   id would overwrite them. When the check itself throws, whether the id
   is taken is unknown: the resume is refused, naming the error."
  [run-id]
  (try
    (workflow/checkpoint-present? (str run-id))
    (catch Exception e
      (let [error (or (ex-message e) (.getName (class e)))]
        (response/throw-anomaly! :anomalies/fault
                                 (messages/t :resume/run-id-unchecked {:run-id (str run-id) :error error})
                                 {:run-id (str run-id) :error error})))))

(defn ^{:stratum 0} print-resume-failure
  "Report a resume that threw, on stderr, for the CLI boundary. `caught`
   is what was thrown (an anomaly map, for most resume refusals) and
   `throwable` the exception carrying it. The message is the anomaly's,
   else the exception's. It is printed in the classified view when the
   agent-runtime classifier matched one of its known error patterns, and
   as `Resume failed: <message>` otherwise. The classifier's catch-all
   (an unmatched error reads as a task-code error) is not shown: for a
   missing run or a refused option it would misdirect."
  [caught throwable]
  (let [message (or (when (map? caught) (:anomaly/message caught))
                    (ex-message throwable)
                    (.getName (class throwable)))
        classification (try+
                         (agent-runtime/classify-error message (ex-data throwable))
                         (catch Object _ nil))]
    (if (:regex classification)
      (binding [*out* *err*]
        (classified-error/print-classified-error classification)
        (flush))
      (display/print-error (messages/t :resume/failed {:error message})))))

(defn- ^{:stratum 0} recorded-resume-mode!
  "Require a local checkpoint before pinning or rewinding. The earlier
   host check rejects governed requests, so any explicit mode left here
   requests local execution. A flag cannot establish the original mode."
  [recorded opts]
  (when (:resume/requires-controller? recorded)
    (response/throw-anomaly! :anomalies/forbidden
                             (messages/t :resume/attested-history)
                             {:resume/reason :attested-history}))
  (case (get-in recorded [:machine-snapshot :execution/mode])
    :local :local
    :governed
    (if (:execution-mode opts)
      (response/throw-anomaly! :anomalies/conflict
                               (messages/t :resume/mode-conflict)
                               {:execution-mode :local :recorded-mode :governed})
      (response/throw-anomaly! :anomalies/unsupported
                               (messages/t :workflow-runner/governed-resume-unsupported)
                               {:execution-mode :governed}))
    (response/throw-anomaly! :anomalies/forbidden
                             (messages/t :resume/mode-unknown)
                             {:resume/reason :unknown-execution-mode})))

(defn- ^{:stratum 0} check-spec-drift!
  "Read the manifest independently of the snapshot. A changed or missing
   spec refuses the resume unless --force requests a warning. Warn when a
   spec hash cannot be checked. Return the recorded spec fields for the
   resumed run's checkpoints, or nil."
  [workflow-id recorded force?]
  (let [manifest (if-let [root (:resume/checkpoint-root recorded)]
                   (workflow/read-checkpoint-manifest (str workflow-id) {:checkpoint/root root})
                   (workflow/read-checkpoint-manifest (str workflow-id)))
        readable (when (and (map? manifest) (not (anomaly/anomaly? manifest))) manifest)
        drift (some-> readable workflow/spec-drift)
        params (when drift
                 {:workflow-id (str workflow-id)
                  :path (:workflow/spec-path drift)
                  :expected (:spec/expected-hash drift)
                  :actual (or (:spec/actual-hash drift) (messages/t :resume/spec-unreadable))})
        spec-run? (some? (get-in recorded [:machine-snapshot :execution/input :spec/path]))]
    (cond
      (and drift force?)
      (display/print-info (messages/t :resume/spec-changed-forced params))

      drift
      (response/throw-anomaly! :anomalies/conflict
                               (messages/t :resume/spec-changed params)
                               (assoc drift :workflow-id (str workflow-id)))

      (:workflow/spec-hash readable) nil

      (nil? readable)
      (display/print-info (messages/t :resume/spec-unverified
                                      {:workflow-id (str workflow-id)
                                       :reason (messages/t :resume/spec-unverified-no-manifest)}))

      spec-run?
      (display/print-info (messages/t :resume/spec-unverified
                                      {:workflow-id (str workflow-id)
                                       :reason (messages/t :resume/spec-unverified-no-hash)})))
    (when (:workflow/spec-hash readable)
      (select-keys readable [:workflow/spec-path :workflow/spec-hash]))))

(defn- ^{:stratum 0} run-repository
  "The repository the resumed run's worktree is cut from: the one its
   snapshot recorded, else (no snapshot restored) the one holding the spec
   the run started from, else the working directory's."
  [recorded recorded-spec]
  (or (get-in recorded [:machine-snapshot :execution/environment-metadata :repo-path])
      (some-> (:workflow/spec-path recorded-spec) worktree/worktree-root)
      "."))

(defn ^{:stratum 0} unowned-resume-anomaly
  "With [:tenancy :require-operator?] set, an anomaly when the recorded run
   carries no valid acting context; otherwise nil. Checked before the
   resume writes anything, so a refusal leaves the run's checkpoint as it
   was."
  [recorded]
  (when (context/require-operator?)
    (let [acting (tenancy/require-acting (:machine-snapshot recorded)
                                         :execution/acting)]
      (when (anomaly/anomaly? acting)
        (anomaly/anomaly :invalid-input
                         (messages/t :resume/operator-required
                                     {:reason (:anomaly/message acting)})
                         {:config/key [:tenancy :require-operator?]})))))

(defn ^{:stratum 0} resolve-resume-workflow
  "Resolve workflow identity for a resumed run, using the CLI's
   default selection profile as fallback. Thin wrapper over the
   component's `resolve-workflow-identity`."
  [reconstructed]
  (let [result (wr/resolve-workflow-identity
                reconstructed
                #(selection-config/resolve-selection-profile :default))]
    (resume-anomaly/throw-resume-anomaly! result)
    result))

(defn- ^{:stratum 0} refuse-nothing-left!
  "Throw when every phase of `full-pipeline` is complete, so `remaining` is
   empty, in a run that is not recorded as completed. An attempt would have
   nothing to run and would fail after announcing a resume. A workflow that
   defines no pipeline runs its legacy phases and is not refused."
  [workflow-id full-pipeline remaining]
  (when (and (seq full-pipeline) (empty? remaining))
    (response/throw-anomaly! :anomalies/conflict
                             (messages/t :resume/no-phase-left {:run-id workflow-id})
                             {:workflow-id workflow-id
                              :phases (mapv :phase full-pipeline)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refuse-live-run!
  "Throw when run `workflow-id` is still running (its runner holds the
   owner lock under its checkpoint root) or when the root or lock cannot be looked up."
  [workflow-id]
  (let [run-id (str workflow-id)
        root   (workflow/run-checkpoint-root run-id events-dir)
        _      (resume-anomaly/throw-resume-anomaly! root)
        owner  (workflow/run-owner run-id root)]
    (resume-anomaly/throw-resume-anomaly! owner)
    (when (some? owner)
      (response/throw-anomaly! :anomalies/conflict
                               (messages/t :resume/run-live
                                           {:run-id run-id
                                            :pid (get owner :owner/pid "?")
                                            :started-at (get owner :owner/started-at "?")})
                               {:run-id run-id :run/owner owner}))))

;; Thin delegations kept for compatibility with existing callers/tests
(defn ^{:stratum 1} read-event-file
  "Read events for a workflow. Thin wrapper — the actual replay lives
   in `event-stream/reader`. Prefer calling the component directly in
   new code."
  [workflow-id]
  (es/read-workflow-events-by-id events-dir workflow-id))

(defn ^{:stratum 1} terminal-status?
  "True when `status` represents a finished workflow."
  [status]
  (contains? terminal-statuses status))

(defn- ^{:stratum 1} resume-facts
  "The `:resume-from` facts the runner publishes as the resume's
   :workflow/resumed: the state and phase it continues from and the
   `pipeline` phases before that phase. `live-snapshot` is the snapshot the
   run continues, nil when it starts a fresh machine."
  [live-snapshot pipeline resumed-at]
  {:from-state (resumed-from-state live-snapshot)
   :from-phase resumed-at
   :skipping (skipped-phases live-snapshot pipeline resumed-at)})

(defn- ^{:stratum 1} apply-from-phase
  "Rewind to `from-phase` when one was requested. A phase the run never
   recorded is refused, not guessed at, and so is a rewind the shared
   rule refuses (`wr/rewind-refusal`, as the operator's retry applies it).
   `checkpoints` is a thunk for the run's persisted workspaces, read only
   for a rewind."
  [reconstructed from-phase checkpoints]
  (let [refusal (when from-phase (wr/rewind-refusal reconstructed from-phase))]
    (cond
      (nil? from-phase) reconstructed
      (not (recorded-phase? reconstructed from-phase))
      (response/throw-anomaly! :anomalies/incorrect
                               (messages/t :resume/unknown-phase {:phase (phase-label from-phase)})
                               {:from-phase from-phase})
      refusal
      (response/throw-anomaly! :anomalies/unsupported
                               (messages/t :resume/rewind-without-results
                                           {:phase (phase-label from-phase)
                                            :phases (str/join ", " (map phase-label (:resume/phases refusal)))})
                               (assoc refusal :from-phase from-phase))
      :else (rewind-to-phase reconstructed
                             (wr/rewind-kept-phases reconstructed from-phase)
                             (checkpoints)))))

(defn- ^{:stratum 1} run-id-for
  "The id the resumed run executes under: `--run-id`, else the restored
   snapshot's own id, else a fresh one. A `--run-id` other than the
   snapshot's starts a new attempt: the snapshot's state under that id,
   so its events never land beside the finished run's (archived) ones.
   The operator's resume launcher passes a fresh one on every retry.

   A snapshot whose run is archived (or in the legacy layout), or live
   but ended (completed, failed or cancelled), is not resumed under its
   own id: it gets a fresh one, as a new attempt, and a `--run-id` naming
   it is refused. Resumed in place, its events would go to a live
   directory its readers do not read, now or once the cleanup archives
   it (see `resumable-in-place?`). A `--run-id` naming another run that has a run
   directory under `events-dir` or a checkpoint is refused: the attempt
   would write into that run.

   SNAPSHOT-ENDED? (its status is terminal) also rules out its own id: a
   run that checkpointed its end but stopped before publishing it has no
   ending event, and must still never continue under its id (N2 2.2)."
  [events-dir workflow-id machine-snapshot run-id-opt snapshot-ended?]
  (let [requested (uuid-option "--run-id" run-id-opt)
        snapshot-id (:execution/id machine-snapshot)
        ;; Not a set literal: the two ids are usually equal, and a literal
        ;; with duplicate elements throws.
        own? (contains? (hash-set (str workflow-id) (str snapshot-id)) (str requested))
        refuse! (fn [message-key]
                  (response/throw-anomaly! :anomalies/conflict
                                           (messages/t message-key {:run-id run-id-opt})
                                           {:run-id run-id-opt}))]
    (cond
      (and requested own? (or snapshot-ended? (not (resumable-in-place? events-dir requested))))
      (refuse! :resume/run-id-archived)
      (and requested (not own?) (or (run-recorded? events-dir requested) (checkpointed? requested)))
      (refuse! :resume/run-id-taken)
      requested requested
      (and snapshot-id (not snapshot-ended?) (resumable-in-place? events-dir snapshot-id)) snapshot-id
      :else (random-uuid))))

;------------------------------------------------------------------------------ Layer 2

;; Public API — invoked by both `mf resume <id>` and `mf run --resume`
(defn ^{:stratum 2} resume-workflow
  "Resume a workflow from its last checkpoint.

   Reconstructs context via the workflow-resume component, trims the
   pipeline to remaining phases, and re-runs via workflow/interface.
   `:backend` in `opts` is the LLM backend the resumed run uses in place
   of the workflow's or config.edn's.

   A run whose machine snapshot records :execution/create-pr? false is
   resumed with :create-pr? false, on a rewind too; so is any run resumed
   with `--no-pr` (`mf resume` and `mf run --resume` both take it). No
   option turns PRs on for a run recorded as opening none. Otherwise the
   resumed run gets no :create-pr?, and release decides as in a new run."
  [workflow-id opts]
  (let [_ (execution-mode/allowed-mode! opts :workflow-runner/governed-resume-unsupported)
        quiet (:quiet opts false)
        _ (when-not quiet
            (display/print-info (messages/t :resume/resuming
                                            {:workflow-id workflow-id})))
        _ (refuse-live-run! workflow-id)
        recorded (wr/reconstruct-context events-dir (str workflow-id))
        _ (resume-anomaly/throw-resume-anomaly! recorded)
        _ (resume-anomaly/throw-resume-anomaly! (unowned-resume-anomaly recorded))
        ;; Shown even when quiet: an unreadable checkpoint file means work
        ;; the run already paid for may be done again.
        _ (doseq [failure (:checkpoint-read-failures recorded)]
            (display/print-info (messages/t :resume/checkpoint-unreadable
                                            {:error (:anomaly/message failure)})))
        mode (recorded-resume-mode! recorded opts)
        no-pr? (pr-creation-disabled? recorded opts)
        ;; `--pin`: the checkpoint GC keeps a pinned run, pinned under the
        ;; root its checkpoint lives in. Nothing to pin is reported, and the
        ;; resume goes on.
        _ (when (:pin opts)
            (let [root (or (:resume/checkpoint-root recorded)
                           (workflow/run-checkpoint-root (str workflow-id) events-dir))
                  ;; A root that cannot be looked up is a failed pin.
                  pinned (cond
                           (anomaly/anomaly? root) root
                           root (workflow/pin-checkpoint! (str workflow-id) {:checkpoint/root root})
                           :else (workflow/pin-checkpoint! (str workflow-id)))]
              (cond
                (anomaly/anomaly? pinned)
                (display/print-info (messages/t :resume/pin-failed
                                                {:run-id (str workflow-id)
                                                 :error (:anomaly/message pinned)}))
                (not quiet)
                (display/print-info (messages/t :resume/pinned {:run-id (str workflow-id)})))))
        ;; A phase whose checkpointed result did not read is rewound to, as
        ;; `--from-phase` would: the snapshot is parked after it, and
        ;; restoring it would run later phases without that output.
        unreadable-phase (wr/unreadable-checkpoint-phase recorded)
        from-phase (or (:from-phase opts) unreadable-phase)
        _ (when (and unreadable-phase (nil? (:from-phase opts)))
            (display/print-info (messages/t :resume/rewinding-to-unreadable
                                            {:phase (phase-label unreadable-phase)})))
        reconstructed (apply-from-phase recorded from-phase
                                        #(wr/extract-workspace-checkpoints (read-event-file workflow-id)))
        ;; Checked before a completed run is reported done: an invalid
        ;; request is refused, not answered "already completed".
        ;; Terminality from the run as recorded: a rewind drops the snapshot.
        resume-run-id (run-id-for events-dir workflow-id (:machine-snapshot reconstructed) (:run-id opts)
                                  (terminal-status? (get-in recorded
                                                            [:machine-snapshot :execution/status])))
        ;; `--correlation-id` lands on the run's lifecycle events; the
        ;; operator's launcher passes its intervention id and waits for
        ;; it. Absent, none is imposed and the runner's default applies
        ;; (the run's own id).
        correlation-id (uuid-option "--correlation-id" (:correlation-id opts))]

    (if (:completed? reconstructed)
      (do (display/print-info (messages/t :resume/already-completed)) nil)

      (let [recorded-spec (check-spec-drift! workflow-id recorded (:force opts))
            completed-phases (:completed-phases reconstructed)
            _ (when-not quiet
                (display/print-info
                 (messages/t :resume/completed-phases
                             {:phases (if (seq completed-phases)
                                        (str/join ", " (map phase-label completed-phases))
                                        (messages/t :resume/completed-phases-none))}))
                (display/print-info
                 (messages/t :resume/events-found
                             {:count (:event-count reconstructed)})))

            ;; From the run as recorded: a rewind drops the snapshot, which
            ;; names the workflow when no spec was recorded.
            identity (resolve-resume-workflow recorded)
            {:keys [workflow-type workflow-version]} identity
            {:keys [workflow]} (load-workflow workflow-type workflow-version {})

            restored-snapshot (:machine-snapshot reconstructed)
            ;; Another id than the run's own: a new attempt, whose events
            ;; and cost are its own.
            new-attempt? (not= (str resume-run-id) (str (or (:execution/id restored-snapshot) workflow-id)))
            ;; The run every attempt continues, kept across new attempt ids
            ;; so effects keyed on it (the release branch and PR) are found
            ;; again. From the recorded snapshot: a rewind drops the
            ;; reconstructed one.
            recorded-snapshot (:machine-snapshot recorded)
            origin-id (or (:execution/origin-id recorded-snapshot)
                          (:execution/id recorded-snapshot)
                          (parse-uuid (str workflow-id)))
            machine-snapshot (some-> restored-snapshot
                                     (assoc :execution/id resume-run-id
                                            :execution/origin-id origin-id)
                                     (cond-> new-attempt? (assoc :execution/metrics {:tokens 0 :cost-usd 0.0
                                                                                     :duration-ms 0})))
            ;; A run that ended :failed or :cancelled is terminal (N2 §8.3):
            ;; its snapshot is not continued, a new attempt starts from it.
            terminal-checkpoint? (and machine-snapshot
                                      (or (:failed? reconstructed)
                                          (when (workflow/cancelled? machine-snapshot) true)))
            ;; The snapshot whose machine the run continues. A new attempt
            ;; from a terminal one starts a fresh machine on the trimmed
            ;; pipeline, not at the state and phase that snapshot recorded.
            live-snapshot (when-not terminal-checkpoint? machine-snapshot)
            resume-workflow (if live-snapshot
                              workflow
                              (wr/trim-pipeline workflow completed-phases))
            _ (resume-anomaly/throw-resume-anomaly! resume-workflow)
            remaining-pipeline (:workflow/pipeline resume-workflow)
            ;; Skipped phases come from the full pipeline: the trimmed one
            ;; no longer holds them.
            full-pipeline (:workflow/pipeline workflow)
            _ (refuse-nothing-left! workflow-id full-pipeline remaining-pipeline)
            facts (resume-facts live-snapshot full-pipeline
                                (resume-phase live-snapshot remaining-pipeline))
            start-phase (:from-phase facts)
            _ (when-not quiet
                (if (= (str resume-run-id) (str (:execution/id restored-snapshot)))
                  (display/print-info
                   (messages/t :resume/restored-workflow-id
                               {:workflow-id resume-run-id}))
                  (display/print-info
                   (messages/t :resume/new-workflow-id
                               {:workflow-id resume-run-id})))
                (when (seq remaining-pipeline)
                  (display/print-info
                   (messages/t :resume/resuming-from-phase
                               {:phase (phase-label start-phase)
                                :count (- (count full-pipeline) (count (:skipping facts)))}))))

            ;; Runtime wiring (CLI concern — stays here)
            event-stream (es/create-event-stream)
            _supervisor (supervisory/attach! event-stream)
            ;; The correlator emits `:supervisory/automation-edge-upserted`
            ;; alongside the supervisory snapshots.
            _correlator (correlator/attach! event-stream)
            control-state (es/create-control-state)
            llm-client (context/create-llm-client workflow nil quiet (:backend opts))
            ;; Called by run-pipeline once it holds the run's owner lock
            ;; (`:on-run-owned`): a resume the lock refuses publishes
            ;; nothing, and the saved sequence is read under the lock.
            publish-as-owner!
            (fn [run-id]
              ;; Resumed under its own id, the run continues its sequence
              ;; (N3 §3.21); a new attempt's id has no saved events yet.
              (es/continue-sequence! event-stream run-id (read-event-file run-id))
              ;; A new attempt keeps the run's workspace checkpoints under its
              ;; own id, so a retry or rewind of the attempt can restore them.
              (when new-attempt?
                (doseq [checkpoint (inherited-workspaces
                                    (wr/extract-workspace-checkpoints (read-event-file workflow-id))
                                    from-phase
                                    (:completed-phases reconstructed))]
                  (es/publish! event-stream (es/workspace-persisted event-stream run-id checkpoint)))))]

        (try
          ;; Governed control path: the resumed run gets the same
          ;; pause/resume/cancel reach as a fresh one, released below.
          (control/register-workflow-control! resume-run-id
                                              control-state
                                              event-stream)
          (let [result (run-pipeline resume-workflow
                                     ;; The run's input on a rewind; a restored snapshot carries its own.
                                     (get reconstructed :input {})
                                     (cond->
                                      {:llm-backend llm-client
                                       :execution-mode mode
                                       :acting (:acting reconstructed)
                                       ;; From the run as recorded: a rewind drops the snapshot.
                                       :repo-path (run-repository recorded recorded-spec)
                                       ;; `--pin` also pins the checkpoints this
                                       ;; attempt writes, under a new run id too.
                                       :checkpoint/pin? (boolean (:pin opts))
                                       ;; The id registered above: ensures events land under
                                       ;; the same id the control plane tracks this run as.
                                       :workflow-id resume-run-id
                                       :on-run-owned publish-as-owner!
                                       ;; Published as the run's :workflow/resumed, in place of
                                       ;; :workflow/started (N3 §3.21).
                                       :resume-from facts
                                       :origin-id origin-id
                                       :workflow-run/correlation-id correlation-id
                                       :event-stream event-stream
                                       :control-state control-state
                                       :resume-machine-snapshot machine-snapshot
                                       :resume-reset-terminal? terminal-checkpoint?
                                       ;; Never event telemetry; a rewind has
                                       ;; already cut them to the kept phases.
                                       :resume-phase-results (when (wr/checkpointed-phase-results recorded)
                                                               (:phase-results reconstructed))
                                       :resume-workspace (:workspace-checkpoint reconstructed)
                                       ;; A new attempt keeps checking against the
                                       ;; spec the run started from.
                                       :checkpoint/spec recorded-spec
                                       :skip-lifecycle-events false
                                       :pre-completed-dag-tasks (:completed-dag-tasks reconstructed)
                                       :pre-completed-artifacts (:completed-dag-artifacts reconstructed)
                                       :pre-completed-dag-branches (:completed-dag-branches reconstructed)
                                       :on-phase-start (fn [_ctx interceptor]
                                                         (when-not quiet
                                                           (display/print-info
                                                            (messages/t :resume/phase-starting
                                                                        {:phase (get-in interceptor [:config :phase])}))))
                                       :on-phase-complete (fn [_ctx _interceptor _result] nil)}
                                       no-pr? (assoc :create-pr? false)))
                final-status (:execution/status result)]
            (when-not (terminal-status? final-status)
              ;; Non-terminal status means run-pipeline returned without
              ;; advancing the FSM to a terminal state; throw so callers
              ;; get a non-zero exit and can detect the resume failure.
              (response/throw-anomaly!
               :anomalies.workflow/resume-non-terminal
               (messages/t :resume/non-terminal-status
                           {:status (or final-status (messages/t :resume/status-missing))
                            :phase (phase-label start-phase)
                             ;; Where this attempt's events are: not the
                             ;; resumed run's id when it is a new attempt.
                            :run-id resume-run-id})
               {:workflow-id workflow-id
                :run-id resume-run-id
                :phase start-phase
                :status final-status}))
            (when-not quiet
              (display/print-info
               (messages/t :resume/completed-status
                           {:status final-status})))
            result)
          (finally
            (control/release-workflow-control! resume-run-id)))))))
