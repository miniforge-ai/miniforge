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
(ns ai.miniforge.workflow.runner-environment
  "Execution environment lifecycle for workflow pipeline.

   Manages worktree and Docker capsule acquisition, release, and
   workspace persistence at phase boundaries. Extracted from runner.clj."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.phase.interface.boundary-commit :as boundary-commit]
   [ai.miniforge.phase.interface.task-base :as task-base]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.boundary.environment :as boundary]
   [ai.miniforge.workflow.checkpoint-branch :as checkpoint-branch]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.environment-notifications :as notifications]
   [ai.miniforge.workflow.environment-records :as records]
   [ai.miniforge.workflow.governed-environment :as governed]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.runner-defaults :as defaults]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0} ^:private env-logger
  (log/create-logger {:min-level :debug :output :human}))

;; Executor function references
(defn ^{:stratum 0} dag-executor-fns
  "DAG executor function references — resolved at call time so with-redefs works."
  []
  {:create-registry dag/create-executor-registry
   :select-exec     dag/select-executor
   :acquire-env!    dag/acquire-environment!
   :executor-type   dag/executor-type
   :available?      dag/executor-available?
   :result-ok?      dag/ok?
   :result-unwrap   dag/unwrap})

;; Configuration
(defn ^{:stratum 0} registry-config-for-mode
  "Build executor registry config for execution mode.
   :governed — Docker/K8s only (no worktree; no-silent-downgrade per N11 §7.4).
   :local    — worktree only."
  [mode executor-config]
  (case mode
    :governed (merge (select-keys (or executor-config {}) [:docker :kubernetes])
                     (when-not executor-config
                       {:docker {:image (defaults/default-docker-image)}}))
    {:worktree {}}))

(defn ^{:stratum 0} with-runtime-config
  "Merge the caller's container-runtime selection config (the CLI sets
   :runtime-kind from MINIFORGE_RUNTIME) into the registry's :docker slot.
   Without an explicit kind the dag-executor auto-probes the host runtime
   (Podman first, then Docker)."
  [registry-config runtime-config]
  (cond-> registry-config
    (and (:docker registry-config) (seq runtime-config))
    (update :docker merge runtime-config)))

(defn ^{:stratum 0} with-probe-deadline
  "Give the registry's :docker and :kubernetes slots DEADLINE-MS, a
   governed run's deadline or nil, so the probes that pick and check its
   capsule executor end by then (N11 §2.2)."
  [registry-config deadline-ms]
  (reduce (fn [config slot]
            (cond-> config
              (and deadline-ms (get config slot)) (assoc-in [slot :deadline-ms] deadline-ms)))
          registry-config
          [:docker :kubernetes]))

(defn ^{:stratum 0} select-capsule-executor
  "Select executor for mode; rejects worktree fallback in governed mode (N11 §7.4)."
  [registry mode {:keys [select-exec executor-type]}]
  (let [raw (case mode
              :governed (select-exec registry)
              (select-exec registry :preferred :worktree))]
    (when-not (and (= :governed mode) raw (= :worktree (executor-type raw)))
      raw)))

(defn ^{:stratum 0} runtime-selection-failure
  "The container-runtime selection error behind an empty capsule slot, or
   nil. A registry slot whose runtime selection failed holds an executor
   of type :unavailable; its availability result carries the selector's
   error ({:code :message :data}). Returns that error with :detail added:
   the message followed by each runtime's reason as `kind: reason` (the
   explicit kind's, or every probed kind's after an auto-probe)."
  [registry {:keys [executor-type available?]}]
  (when-let [error (when (and (map? registry) available?)
                     (some (fn [exec]
                             (when (= :unavailable (executor-type exec))
                               (get-in (available? exec) [:data :error])))
                           (vals registry)))]
    (let [data    (:data error)
          reasons (->> (get data :probed [data])
                       (keep (fn [{:keys [kind reason]}]
                               (when (and kind reason)
                                 (str (name kind) ": " reason))))
                       (str/join "; "))]
      (assoc error :detail (cond-> (str (:message error))
                             (seq reasons) (str " (" reasons ")"))))))

(defn ^{:stratum 0} check-executor-for-mode
  "Validate executor / mode pairing per the N11 §7.4 invariant.

   Returns nil when the pair is acceptable, or an `:unavailable`
   anomaly when `:governed` mode was requested but no capsule executor
   was supplied. The anomaly's `:anomaly/data` carries `:mode` and a
   `:hint` string for surface code that wants to suggest remediation.
   Given the `selection-failure` that left the capsule slot empty (see
   `runtime-selection-failure`), the anomaly names it, and its data
   carries it under `:runtime-selection`.

   This is the canonical, anomaly-returning entry point. Boundary
   sites that need to escalate to a thrown error (e.g.
   `acquire-execution-environment!`) inline a `response/throw-anomaly!`
   at the call site rather than calling a separate thrower."
  ([executor mode]
   (check-executor-for-mode executor mode nil))
  ([executor mode selection-failure]
   (when (and (nil? executor) (= :governed mode))
     (if selection-failure
       (anomaly/anomaly :unavailable
                        (messages/t :governed/runtime-selection-failed
                                    {:detail (:detail selection-failure)})
                        {:mode :governed
                         :hint (messages/t :governed/runtime-selection-hint)
                         :runtime-selection (dissoc selection-failure :detail)})
       (anomaly/anomaly :unavailable
                        (messages/t :governed/no-capsule)
                        {:mode :governed
                         :hint (messages/t :governed/no-capsule-hint)})))))

;; Environment record construction
(def ^{:stratum 0} build-env-record records/build)

(def ^{:stratum 0} release-execution-environment!
  "Release nil-safely; ordinary failures warn, critical causes propagate."
  boundary/release!)

(defn- ^{:stratum 0} boundary-phase
  [phase-ctx]
  (if-some [current-phase (get phase-ctx :execution/current-phase)]
    current-phase
    (if-some [last-phase (context/active-or-last-phase phase-ctx)]
      last-phase
      :unknown)))

(defn- ^{:stratum 0} persist-opts
  "Build the opts map passed to `dag/persist-workspace!`. Keeps map
   construction key-value with all derivations lifted into the let so
   readers see the shape of the call without a cond-> obscuring it.
   The commit message names in trailers every phase whose work the commit
   holds: PHASE, and any earlier phase whose own persist committed nothing
   (`track-unpersisted`), so release can tell implement's work from what a
   checking phase left behind. `:base-sha` is the commit the environment
   was cut from, which a local persist bundles from."
  [context phase env-id]
  (let [metadata    (get context :execution/environment-metadata)
        branch      (get context :execution/task-branch)
        base-branch (:base-branch metadata)
        base-sha    (:base-sha metadata)
        phases      (sort-by name (conj (set (get context :execution/unpersisted-phases)) phase))
        message     (boundary-commit/with-phase-trailers
                      (messages/t :env/persist-message {:phase (name phase)})
                      phases)]
    (cond-> {:message     message
             :workdir     (get context :execution/worktree-path)
             :workflow-id (get context :execution/id)
             :task-id     env-id}
      branch      (assoc :branch branch)
      base-branch (assoc :base-branch base-branch)
      base-sha    (assoc :base-sha base-sha))))

(defn- ^{:stratum 0} gate-denial
  "How the gates judged phase RAN in PHASE-CTX: :secrets-detected when
   :no-secrets denied it, :gate-denied when another gate did, else nil."
  [phase-ctx ran]
  (let [result (get-in phase-ctx [:execution/phase-results ran])]
    (cond
      (some #(= :no-secrets (:gate %)) (:phase/gate-failures result)) :secrets-detected
      (seq (:phase/gate-errors result)) :gate-denied)))

(defn ^{:stratum 0} refuse-non-executor!
  "Throw an :anomalies/incorrect anomaly when a run is handed an
   `executor` that is not a TaskExecutor. Every phase boundary persists
   through it, and a value that is not one throws there; the persist's
   catch would log that as a warning and leave the phase unpersisted, while
   the run went on to complete."
  [workflow-id executor]
  (when (and (some? executor) (not (satisfies? dag/TaskExecutor executor)))
    (response/throw-anomaly! :anomalies/incorrect
                             (messages/t :env/not-an-executor {:workflow-id (str workflow-id)
                                                               :executor (pr-str (type executor))})
                             {:workflow/id workflow-id :executor/type (type executor)})))

(defn ^{:stratum 0} refuse-local-when-governed-required!
  "Throw an :anomalies/forbidden anomaly when the user config requires
   governed execution (read strictly, see
   `config/user-config-requires-governed?`) and the run is not governed:
   its `execution-mode` is anything but :governed, or it was handed a
   pre-acquired `executor` that runs on the host (a :worktree executor,
   which a host-guarded wrapper reports too). Every pipeline run passes
   through here before it acquires or reuses an environment, so this
   covers DAG child tasks, resumed runs, chain steps and runs handed a
   pre-acquired executor."
  [workflow-id execution-mode executor]
  (when (and (or (not= :governed execution-mode)
                 (and executor (= :worktree (dag/executor-type executor))))
             (config/user-config-requires-governed?))
    (response/throw-anomaly! :anomalies/forbidden
                             (messages/t :env/governed-required {:workflow-id (str workflow-id)})
                             {:workflow/id workflow-id :execution-mode execution-mode})))

(defn ^{:stratum 0} refuse-network-access-when-governed!
  "Throw an :anomalies/forbidden anomaly when a governed run's LLM client
   gives the Codex agent network access (`network-access?`, from
   [:llm :codex :network-access?]). In a governed run the agent CLI runs in
   the task capsule, under the capsule's network settings; this setting
   lifts the Codex sandbox's own network block inside it, which a governed
   run keeps, so it is for local runs only. Called
   beside `refuse-local-when-governed-required!`, so it covers the same
   runs: DAG child tasks, resumed runs, chain steps and plan runs."
  [workflow-id execution-mode network-access?]
  (when (and (= :governed execution-mode) network-access?)
    (response/throw-anomaly! :anomalies/forbidden
                             (messages/t :env/network-access-local-only {:workflow-id (str workflow-id)})
                             {:workflow/id workflow-id
                              :execution-mode execution-mode
                              :config/key [:llm :codex :network-access?]})))

(def ^{:stratum 0} ^:private environment-options
  "Run options that need an execution environment, each with the test for
   a value that needs one."
  [[:execution-mode #{:governed}]
   [:executor some?]
   [:environment-id some?]
   [:worktree-path some?]
   [:sandbox-workdir some?]
   [:resume-workspace some?]
   [:expected-start-commit some?]])

(defn- ^{:stratum 0} pin-checkpoint-commit!
  "For a CHECKPOINT that recorded its commit, the result of putting its
   branch at that commit; otherwise RESTORED, the bundle restore's result.
   The bundle's tip is the task's latest persist, which on a rewind is work
   the re-run must not start from. The pin runs whether or not the restore
   worked: it needs only the commit, which the host repo often holds."
  [repo-path {:keys [branch commit-sha]} restored]
  (if commit-sha
    (checkpoint-branch/pin-branch! (or repo-path ".") branch commit-sha)
    restored))

(defn- ^{:stratum 0} restore-refusal
  "A `:conflict` anomaly when CHECKPOINT recorded its commit and RESULT,
   what `restore-local-workspace-checkpoint!` returned for it, is a
   failure; nil otherwise, including when no restore ran. A checkpoint
   without a commit has nothing to hold the branch to, so its failed
   restore only warns, as before."
  [{:keys [branch commit-sha bundle-path]} result]
  (when (and commit-sha (some? result) (not (dag/ok? result)))
    (anomaly/anomaly :conflict
                     (messages/t :env/restore-refused {:branch     branch
                                                       :commit-sha commit-sha
                                                       :error      (get-in result [:error :message])})
                     {:workspace/branch      branch
                      :workspace/commit-sha  commit-sha
                      :workspace/bundle-path bundle-path
                      :restore/error         (:error result)})))

(defn- ^{:stratum 0} pinned-commit
  "The commit PINNED holds for a CHECKPOINT that recorded its commit; nil
   when nothing was pinned. PINNED is what
   `restore-local-workspace-checkpoint!` returned."
  [{:keys [commit-sha]} pinned]
  (when (and commit-sha (some? pinned) (dag/ok? pinned))
    (dag/unwrap pinned)))

(defn- ^{:stratum 0} start-mismatch
  "A `:conflict` anomaly when a worktree for BRANCH that must start at
   EXPECTED has its HEAD at ACTUAL instead; nil when they match. ACTUAL is
   nil when HEAD could not be read, which is a mismatch."
  [branch expected actual]
  (when (not= expected actual)
    (anomaly/anomaly :conflict
                     (messages/t :env/resume-start-mismatch {:branch   branch
                                                             :expected expected
                                                             :actual   actual})
                     {:workspace/branch     branch
                      :workspace/commit-sha expected
                      :workspace/start-sha  actual})))

(defn- ^{:stratum 0} worktree-head
  "HEAD of ENVIRONMENT's worktree, or nil when it cannot be read. When the
   read throws, as it does on an interrupt, ENVIRONMENT is released before
   the cause propagates: the runner installs its own cleanup only after
   acquisition returns."
  [environment]
  (try+ (boundary/head-sha (:worktree-path environment))
        (catch Object _
          (cleanup/after-failure!
           (:throwable &throw-context)
           #(boundary/release! (:executor environment) (:environment-id environment))))))

(defn- ^{:stratum 0} release-acquired!
  "Release ENVIRONMENT, and the host worktree a governed capsule holds."
  [environment]
  (cleanup/finish!
   #(boundary/release! (:executor environment) (:environment-id environment))
   #(boundary/release! (:worktree-executor environment) (:worktree-environment-id environment))))

(defn ^{:stratum 0} track-pushed
  "PHASE-CTX with :execution/pushed-sha set to the commit the boundary
   persist that returned RESULT put on the remote branch: the one it
   pushed, or HEAD when it found the branch already there (`:on-remote?`).
   A persist that committed without pushing, was skipped or failed leaves
   the last one as it was."
  [result phase-ctx]
  (let [{:keys [pushed? on-remote? commit-sha]} (when (and (some? result) (dag/ok? result))
                                                  (dag/unwrap result))]
    (cond-> phase-ctx
      (and (or pushed? on-remote?) (seq commit-sha)) (assoc :execution/pushed-sha commit-sha))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} warn-acquired-egress!
  "Warn about governed ENVIRONMENT's egress (`notifications/warn-open-egress!`).
   When the warning throws, as its publication does on an interrupt,
   ENVIRONMENT and its host worktree are released before the cause
   propagates: the runner installs its own cleanup only after acquisition
   returns."
  [event-stream run-id environment]
  (try+ (notifications/warn-open-egress! env-logger event-stream run-id environment)
        (catch Object _
          (cleanup/after-failure! (:throwable &throw-context) (partial release-acquired! environment)))))

(defn ^{:stratum 1} refuse-skipped-environment-conflict!
  "Throw an :anomalies/incorrect anomaly when OPTS skip the execution
   environment (`:skip-environment?`) and also carry an option that needs
   one (`environment-options`): a governed run, an executor, environment or
   workspace path the caller supplied, a workspace to restore or a start
   commit to check. Running would ignore one of the two, or hand phases a
   workspace whose work is never persisted."
  [workflow-id opts]
  (when-let [option (when (:skip-environment? opts)
                      (some (fn [[k needs?]] (when (needs? (get opts k)) k)) environment-options))]
    (response/throw-anomaly! :anomalies/incorrect
                             (messages/t :env/skip-conflict {:workflow-id (str workflow-id)
                                                             :option (str option)})
                             {:workflow/id workflow-id :option option})))

(defn- ^{:stratum 1} started-at-checkpoint
  "ENVIRONMENT when its worktree's HEAD is the commit its CHECKPOINT was
   pinned at, or when nothing was pinned; otherwise the `start-mismatch`
   anomaly, after releasing ENVIRONMENT. Other attempts share the branch,
   so one can move it between the pin and `git worktree add`. HEAD is read
   from the worktree here: the environment's recorded `:base-sha` falls
   back to what the provisioner resolved when HEAD cannot be read."
  [checkpoint pinned environment]
  (let [expected (pinned-commit checkpoint pinned)
        mismatch (when (and expected environment)
                   (start-mismatch (:branch checkpoint) expected (worktree-head environment)))]
    (if mismatch
      (do (boundary/release! (:executor environment) (:environment-id environment))
          mismatch)
      environment)))

(defn ^{:stratum 1} require-start! [expected branch environment]
  (when expected
    (let [actual (when environment (worktree-head environment))]
      (when (not= expected actual)
        (boundary/release! (:executor environment) (:environment-id environment))
        (response/throw-anomaly! :anomalies.executor/acquisition-failed
                                 (messages/t :env/pinned-start-mismatch
                                             {:branch branch :expected expected :actual actual})
                                 {:workspace/commit-sha expected :workspace/start-sha actual}))))
  environment)

(defn- ^{:stratum 1} restore-local-workspace-checkpoint!
  "Restore a persisted local workspace branch before acquiring a worktree.

   Local resume must make the last persisted branch visible before
   `git worktree add` runs. Governed runtimes restore inside the capsule;
   local worktrees are acquired from a host ref, so the host ref has to
   exist first. A checkpoint that recorded its commit then has the branch
   put at it (`pin-checkpoint-commit!`).

   Returns that result, an error result when it threw, or nil when there is
   nothing to restore."
  [executor repo-path {:keys [bundle-path branch] :as checkpoint}]
  (when (and executor bundle-path branch)
    (try
      (let [result (dag/restore-workspace! executor nil
                                           {:host-repo-path (or repo-path ".")
                                            :workdir (or repo-path ".")
                                            :bundle-path bundle-path
                                            :branch branch})]
        (when-not (dag/ok? result)
          (log/warn env-logger :workflow :workflow/restore-failed
                    {:message (messages/t :env/restore-failed
                                          {:error (str result)})
                     :data checkpoint}))
        (pin-checkpoint-commit! repo-path checkpoint result))
      (catch Exception e
        (boundary/preserve-critical! e)
        (log/warn env-logger :workflow :workflow/restore-failed
                  {:message (messages/t :env/restore-failed
                                        {:error (ex-message e)})
                   :data checkpoint})
        (dag/err :archive-restore-failed (str (ex-message e)))))))

(defn ^{:stratum 1} persist-workspace-at-phase-boundary!
  "Persist workspace at phase completion.

   Both modes (:governed and :local) participate. :governed pushes to a
   remote via the docker/k8s tier's `git-persist!`; :local writes a git
   bundle via the worktree tier's `archive-bundle!` so work survives
   `release-environment!`.

   Earlier this was guarded on :governed only, which combined with the
   worktree tier's no-op `persist-workspace!` meant local-mode tasks
   lost their work the moment the scratch worktree was torn down. Per
   the fidelity goal in N11 §7.4, local should match governed in not
   destroying work on failure.

   A phase its gates denied is not published, and no phase publishes a
   worktree whose outgoing changes carry a secret (gate/outgoing-secrets
   runs before every commit or push). When :no-secrets denied it, or the
   scan finds a secret, nothing is committed at all: a commit would carry the secret into
   history, and the next successful phase's push sends history. When
   another gate denied it, or the worktree cannot be scanned, the work is
   committed but not pushed (`:push? false`); the next persist that can
   scan it and finds nothing pushes the held commits. A phase a governed
   run's guard refused (`:execution/governed-refusal`) ran nothing, so
   nothing is committed or pushed for it."
  [context phase-ctx]
  (let [executor (get context :execution/executor)
        env-id   (get context :execution/environment-id)
        mode     (get context :execution/mode)
        ;; The phase step enriches its own context with the worktree it
        ;; ran in; a loop context that never carried the path must not
        ;; turn an allowed implement into work that is never committed.
        workdir  (or (get context :execution/worktree-path)
                     (get phase-ctx :execution/worktree-path))
        ;; The phase that just ran is the one the pre-step context was on:
        ;; PHASE-CTX's current phase has already advanced to the next one
        ;; (or back to implement on a redirect).
        phase    (boundary-phase context)
        denial   (gate-denial phase-ctx phase)
        ;; The :no-secrets check over what a commit or push would publish,
        ;; run only when the persist would otherwise go ahead.
        scan     (delay (gate/outgoing-secrets (assoc context
                                                      :execution/worktree-path workdir
                                                      :execution/task-base-refs (task-base/recorded-refs phase-ctx))))
        found?   (fn [error-type] (some #(= error-type (:type %)) (:errors @scan)))
        ;; Governed mode pushes to a remote via the capsule, so it persists with
        ;; or without a host worktree. LOCAL mode archives a git bundle of the
        ;; worktree — with NO worktree-path there is nothing to archive and the
        ;; git tier falls back to the process CWD, committing the HOST repo.
        ;; That is what let a caller that drove run-pipeline without a sandbox
        ;; leak a real commit into the live worktree. So local persistence
        ;; requires a worktree.
        skip     (cond
                   (get phase-ctx :execution/governed-refusal) :phase-refused
                   (= :secrets-detected denial) :secrets-detected
                   (get-in context [:execution/opts :skip-environment?]) :environment-skipped
                   (nil? executor) :no-executor
                   (nil? env-id) :no-environment-id
                   (not (or (= :governed mode) workdir)) :no-worktree
                   ;; Whatever phase is persisting, a commit or push must not
                   ;; carry a credential an earlier phase left in the worktree
                   ;; (a redirect after a denial runs other phases over it).
                   (found? :secrets-detected) :secrets-detected)]
    (if skip
      ;; A skipped persist is a silent loss of work unless it is said out
      ;; loud: trap-bench series 4/5 read an allowed implement whose fix
      ;; was never on the task branch, with nothing in the log or events.
      ;; A run that skipped its environment has no workspace to lose.
      (do ((if (= :environment-skipped skip) log/info log/warn)
           env-logger :workflow :workflow/persist-skipped
           {:message (messages/t :env/persist-skipped
                                 {:phase (name phase) :reason (name skip)})
            :data {:phase phase :reason skip :mode mode
                   :environment-id? (some? env-id)
                   :worktree? (some? workdir)}})
          nil)
      (try
        (let [;; Unscanned work is committed but held back from the remote
              ;; until a later persist can inspect it and finds nothing.
              hold   (or denial (when (found? :worktree-uninspectable) :worktree-uninspectable))
              _      (when (= :worktree-uninspectable hold)
                       (log/warn env-logger :workflow :workflow/persist-unscanned
                                 {:message (messages/t :env/persist-unscanned {:phase (name phase)})
                                  :data {:phase phase :reason hold}}))
              result (dag/persist-workspace! executor env-id
                                             (cond-> (-> (persist-opts context phase env-id)
                                                         ;; A governed capsule has its own
                                                         ;; checkout (/workspace by default);
                                                         ;; the host worktree path does not
                                                         ;; exist inside it.
                                                         (assoc :workdir (or (get context :execution/capsule-workdir)
                                                                             workdir)))
                                               hold (assoc :push? false)))
              data   (when (dag/ok? result) (dag/unwrap result))]
          (cond
            (not (dag/ok? result))
            (log/warn env-logger :workflow :workflow/persist-rejected
                      {:message (messages/t :env/persist-rejected
                                            {:phase (name phase)
                                             :code (str (get-in result [:error :code]))})
                       :data {:phase phase :result result}})

            (and (:persisted? data) (false? (:pushed? data)))
            (log/warn env-logger :workflow :workflow/persist-held
                      {:message (messages/t :env/persist-held {:phase (name phase)})
                       :data {:phase phase :reason hold :branch (:branch data)}})

            (:persisted? data)
            (notifications/announce! env-logger context phase env-id data)

            :else
            (log/info env-logger :workflow :workflow/persist-no-changes
                      {:message (messages/t :env/persist-no-changes {:phase (name phase)})
                       :data {:phase phase :branch (:branch data)}}))
          result)
        (catch Exception e
          (boundary/preserve-critical! e)
          (log/warn env-logger :workflow :workflow/persist-failed
                    {:message (messages/t :env/persist-failed
                                          {:error (ex-message e)})
                     :data {:phase phase :error (ex-message e)}})
          nil)))))

(defn ^{:stratum 1} track-unpersisted
  "PHASE-CTX noting whether the boundary persist that returned RESULT
   committed the work of the phase CONTEXT ran. A persist that was skipped,
   rejected or threw leaves that work in the worktree for the next
   boundary commit, which must name this phase too: otherwise implement's
   work committed at verify's boundary reads as a verify by-product. A
   phase the governed guard refused ran nothing, so it is not noted."
  [context phase-ctx result]
  (cond
    (and (some? result) (dag/ok? result)) (dissoc phase-ctx :execution/unpersisted-phases)
    (get phase-ctx :execution/governed-refusal) phase-ctx
    :else (update phase-ctx :execution/unpersisted-phases (fnil conj #{}) (boundary-phase context))))

(defn ^{:stratum 1} track-unpublished
  "PHASE-CTX noting the phase CONTEXT ran, as :execution/unpublished-phases,
   when the boundary persist that returned RESULT did not put its work on
   the remote: it was skipped, failed or threw, or held HEAD back
   (`:pushed? false`). A persist that pushed, or found the remote branch at
   HEAD (`:on-remote?`), clears them, since every earlier commit is in
   HEAD. Two leave them as they were: nothing to do reported without
   asking a remote (the local tier's), and a held persist whose HEAD is
   the commit this run last put on the branch (:execution/pushed-sha). A
   held persist that committed has a new HEAD, so only one with nothing
   to commit can match; it adds no work."
  [context result phase-ctx]
  (let [{:keys [pushed? on-remote? no-changes? commit-sha]} (when (and (some? result) (dag/ok? result))
                                                              (dag/unwrap result))]
    (cond
      (or (true? pushed?) (true? on-remote?)) (dissoc phase-ctx :execution/unpublished-phases)
      (or (true? no-changes?)
          (and (some? commit-sha) (= commit-sha (:execution/pushed-sha phase-ctx)))) phase-ctx
      :else (update phase-ctx :execution/unpublished-phases (fnil conj #{}) (boundary-phase context)))))

(defn ^{:stratum 1} warn-pre-acquired-egress!
  "Warn about the egress of a governed capsule its caller acquired before
   the run, as `mf run --sandbox` does: `opts` carries its :executor,
   :environment-id and :environment-metadata. A capsule whose metadata does
   not report its egress is warned about as not confirmed restricted
   (`notifications/warn-open-egress!`). Nothing for a local run."
  [opts]
  (when (= :governed (:execution-mode opts))
    (notifications/warn-open-egress! env-logger (:event-stream opts) (:workflow-id opts)
                                     (select-keys opts [:environment-id :environment-metadata]))))

;------------------------------------------------------------------------------ Layer 2

;; Full acquisition and release
(defn ^{:stratum 2} acquire-execution-environment!
  "Acquire an isolated execution environment before pipeline starts.
   Boundary wrapper around the anomaly-returning executor availability check.

   Returns an env map. Explicit acquisition refusals throw in either mode.
   Unavailable local executors and unexpected local exceptions still return nil. Governed
   acquisition failure deliberately escalates for legacy runner callers that
   rely on try+ exception flow; prefer anomaly-returning helpers such as
   `check-executor-for-mode` for non-boundary branching. A local resume whose
   checkpoint commit cannot be restored (`restore-refusal`) throws
   `:anomalies.executor/acquisition-failed` and acquires nothing: a
   worktree cut from the branch as it stands would start from the wrong
   commit. A worktree that does not start at the pinned commit
   (`start-mismatch`) is released and throws the same anomaly.

   A governed capsule whose egress is open is warned about once it is
   acquired (`notifications/warn-open-egress!`): on the environment log,
   and as an event for run `run-id` on `event-stream`. A warning that
   throws releases the capsule and its host worktree first
   (`warn-acquired-egress!`).

   `runner-preparation/acquire-environment`, its only caller, runs
   `refuse-local-when-governed-required!` first."
  [workflow-id {:keys [repo-url branch repo-path execution-mode executor-config
                       runtime-config resume-workspace merge-parents host-base-branch deadline-ms event-stream
                       run-id]}]
  (let [mode (get {:governed :governed} execution-mode :local)
        acquired
        (try+
          (let [fns      (dag-executor-fns)
                config   (-> (registry-config-for-mode mode executor-config)
                             (with-runtime-config runtime-config)
                             (with-probe-deadline (when (= :governed mode) deadline-ms)))
                registry ((:create-registry fns) config)
                executor (select-capsule-executor registry mode fns)
                branch   (or (:branch resume-workspace) branch)
                env-config (cond-> {}
                             repo-url (assoc :repo-url repo-url)
                             branch   (assoc :branch branch)
                             repo-path (assoc :repo-path repo-path)
                             ;; The run's deadline, when it has one (N11
                             ;; §2.2). A capsule's executor gives it the
                             ;; time left at launch, so it stops itself by
                             ;; then. A local run has one only when its
                             ;; caller gave it one, as a parent run does
                             ;; its child, and its worktree executor gets
                             ;; it too.
                             deadline-ms
                             (assoc :deadline-ms deadline-ms)
                             ;; A governed DAG task's parents, which its
                             ;; capsule merges after the clone checks out
                             ;; the first (`task-sub-opts`).
                             merge-parents
                             (assoc :workspace/merge-parents merge-parents)
                             ;; The base of a governed DAG task's host
                             ;; worktree (`governed/acquire!`).
                             host-base-branch
                             (assoc :host-base-branch host-base-branch))]
            (when-let [a (check-executor-for-mode
                          executor mode
                          (when-not executor (runtime-selection-failure registry fns)))]
              ;; Boundary throw: acquire-execution-environment! is the
              ;; runner's escalation point for governed-mode unavailability.
              ;; The slingshot shape preserves the contract that legacy
              ;; try+ callers above this layer rely on.
              (response/throw-anomaly! :anomalies.executor/unavailable
                                       (:anomaly/message a)
                                       (merge {:anomaly.executor/mode (get-in a [:anomaly/data :mode])
                                               :hint (get-in a [:anomaly/data :hint])}
                                              (select-keys (:anomaly/data a) [:runtime-selection]))))
            (let [restored (when (= :local mode)
                             (restore-local-workspace-checkpoint! executor repo-path resume-workspace))]
              ;; A refused restore stops here, before a worktree is cut.
              (or (restore-refusal resume-workspace restored)
                  (when executor
                    (if (= :governed mode)
                      (governed/acquire! executor workflow-id mode env-config fns)
                      (started-at-checkpoint
                       resume-workspace restored
                       (build-env-record executor workflow-id mode env-config fns)))))))
          (catch [:anomaly/category :anomalies.executor/acquisition-failed] _
            (boundary/preserve-critical! (:throwable &throw-context))
            (throw+))
          (catch Object _
            (let [e (:throwable &throw-context)]
              (boundary/preserve-critical! e)
              (when (= :governed mode) (throw+))
              (log/warn env-logger :workflow :workflow/env-acquisition-failed
                        {:message (messages/t :env/acquisition-failed {:error (ex-message e)})})
              nil)))]
    ;; Thrown outside the try, whose local-mode catch only warns.
    (when (anomaly/anomaly? acquired)
      (response/throw-anomaly! :anomalies.executor/acquisition-failed
                               (:anomaly/message acquired)
                               (:anomaly/data acquired)))
    (when (= :governed mode)
      (warn-acquired-egress! event-stream run-id acquired))
    acquired))

(comment ::workflow-environment-lifetime)
