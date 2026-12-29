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
(ns ai.miniforge.workflow.context
  "Execution context management.

   Handles creation and manipulation of workflow execution context,
   including FSM state transitions and metrics merging.

   ## Execution Context Schema

   The execution context is a flat map passed through the workflow pipeline.
   Keys use the :execution/ namespace prefix unless otherwise noted.

   ### Identity & Status
   :execution/id               — UUID for this workflow run
   :execution/workflow         — Workflow configuration map
   :execution/workflow-id      — UUID from workflow config
   :execution/workflow-version — Version string from workflow config
   :execution/status           — Derived from the authoritative execution
                                 machine snapshot:
                                 :pending | :running | :paused | :completed |
                                 :failed | :cancelled |
                                 :completed-with-warnings
   :execution/cancellation     — Who cancelled a :cancelled run and from where
                                 (`es/cancel!`'s record), for its
                                 :workflow/cancelled event
   :execution/fsm-machine      — Compiled execution machine for this run
   :execution/fsm-state        — Authoritative machine snapshot

   ### Input / Output
   :execution/input            — Input data for the workflow (task spec, etc.)
   :execution/output           — Final workflow output (set on completion)

   ### Environment Model (N6)
   The workflow runs inside an acquired execution environment (Docker container
   or git worktree). Three keys track the environment lifecycle:

   :execution/executor         — TaskExecutor instance (Docker or worktree
                                 strategy). Carries the release-environment!
                                 method used at workflow teardown.
   :execution/environment-id   — Opaque ID for the acquired execution
                                 environment; passed to release-environment!
                                 at workflow teardown.
   :execution/worktree-path    — Resolved working directory within the
                                 environment; agents write code directly here.

   Code changes are NOT serialized into phase results. Instead they live in
   the environment's git working tree and are captured via PR diff at release
   time (see Phase Result Schema below).

   ### Phase Execution
   :execution/phase-results    — Map of phase-name → phase result (see below)
   :execution/current-phase    — Derived projection of the active machine state
   :execution/phase-index      — Derived projection of the active machine state
   :execution/redirect-count   — Derived from machine context
   :execution/unpersisted-phases — Phases whose boundary persist committed
                                 nothing; the next boundary commit names them
   :execution/pushed-sha       — The commit a boundary persist last put on
                                 the remote branch
   :execution/unpublished-phases — Phases whose boundary persist did not
                                 put their work on the remote, until a
                                 later persist does. Both live only in the
                                 run's context, not its checkpoint, and
                                 are read only for a DAG task's result
   :execution/gate-failure-history — Every gate-denied phase result's
                                 {:phase :gate-failures}, oldest first;
                                 :execution/phase-results keeps only the
                                 latest. Not persisted.

   ### Phase Result Schema
   Entries in :execution/phase-results follow the shape:

     {:status         :success | :failure | :already-implemented | :retrying
      :environment-id  opaque ID of the environment where changes landed
      :summary         agent's human-readable description of what was done
      :metrics         map of phase-specific metrics (see per-phase shapes)}

   Phase-specific :metrics content:
     :implement  → {:tokens N :duration-ms N}
     :verify     → {:tokens N :duration-ms N :pass-count N :fail-count N
                    :test-output string}
     :release    → {:tokens N :duration-ms N :pr-url string :branch string
                    :commit-sha string}

   NOTE: Phase results do NOT carry :code/files or any serialized code.
   Code provenance is derived from the PR diff at release time.

   ### Artifacts & Tracking
   :execution/artifacts        — Vector of lightweight provenance artifacts
                                 produced by phases (not serialized code)
   :execution/metrics          — Accumulated metrics:
                                 {:tokens N :cost-usd N :duration-ms N}
   :execution/started-at       — System time millis at workflow start
   :execution/ended-at         — System time millis at workflow end

   ### Error Handling
   :execution/errors           — DEPRECATED: use :execution/response-chain
   :execution/response-chain   — Structured response chain (per-phase
                                 success/failure tracking)

   ### Logging
   :execution/logger           — Structured logger (logging.interface).
                                 Always set: the caller's :logger from
                                 opts when supplied, else a default
                                 debug-level human-output logger.
                                 Normalized at context creation (the one canonical
                                 writer) — consumers guard on this key
                                 for best-effort warning paths and must
                                 never mint their own. Never persisted
                                 (checkpoint-store-records whitelists keys).

   ### Policy Judge
   :execution/judge-verdicts   — Atom of the LLM judge's answers in this
                                 run, by rule and file content. The policy
                                 gates read and add to it, so a file
                                 unchanged since an earlier round or phase
                                 keeps its verdict. Never persisted: a
                                 resumed run starts with none. Not in the
                                 run's result (`returned-context` drops it).

   ### Pass-Through from opts
   :llm-backend    — LLM backend configuration
   :artifact-store — Artifact persistence store
   :knowledge-store — Knowledge base store
   :event-stream   — Event stream for telemetry and gate decisions
   :policy-packs   — Policy packs the pack gates evaluate
   (the full list is execution-passthrough-option-keys)"
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.interface :as es]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.checkpoint-store-paths :as checkpoint-paths]
            [ai.miniforge.workflow.fsm :as fsm]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private unrecorded-cancellation
  "N3 requires a cancel's requester and source. A stop set with no record
   (`es/cancel!` with one argument, which only the control-plane adapter's
   uncalled `send-command` does) reports this."
  {:cancel/requested-by "unknown" :cancel/source :api})

(defn ^{:stratum 0} cancelled?
  "True for a run that ended :cancelled (N2 2.2)."
  [ctx]
  (= :cancelled (:execution/status ctx)))

(defn ^{:stratum 0} returned-context
  "CTX as a run returns it to its caller: without :execution/judge-verdicts,
   which only the run's gates read and which holds every file revision they
   judged."
  [ctx]
  (dissoc ctx :execution/judge-verdicts))

;------------------------------------------------------------------------------ Internal helpers
(def ^{:stratum 0} execution-passthrough-option-keys
  "Execution options that are copied onto the top-level workflow context."
  [:llm-backend :artifact-store :knowledge-store
   :on-phase-start :on-phase-complete
   :executor :environment-id :sandbox-workdir
   :on-chunk :event-stream :worktree-path
   :source-root :disable-dag-execution
   ;; An embedder's policy packs. The pack gates read ctx :policy-packs, and
   ;; :policy-verify / :policy-review fall back to the shipped standards
   ;; pack only when it is absent, so it must reach the context.
   :policy-packs
   ;; Threaded by run-chain so every step of one ETL invocation shares
   ;; it; lifecycle events read it from the context (see runner-events).
   :workflow-run/correlation-id])

(defonce ^{:stratum 0} ^:private default-execution-logger
  ;; :min-level :debug, matching runner-logger and the strictest of the
  ;; per-reader fallbacks this default replaces (release.clj used a
  ;; :debug fallback) — a quieter default here would silently drop
  ;; debug entries those paths used to emit.
  (log/create-logger {:min-level :debug :output :human}))

(defn- ^{:stratum 0} reset-terminal-snapshot-fields
  [machine-snapshot workflow]
  (-> machine-snapshot
      (dissoc :execution/ended-at
              :execution/phase-error-offset
              :execution/attempt-phase
              :workflow/evidence-bundle-id
              :execution/output
              :execution/completed-with-warnings?)
      (assoc :execution/errors []
             :execution/response-chain (response/create (:workflow/id workflow))
             :execution/metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}
             :execution/started-at (System/currentTimeMillis))))

(defn ^{:stratum 0} sync-machine-projections
  "Project workflow fields from the authoritative machine snapshot."
  [ctx]
  (let [machine (:execution/fsm-machine ctx)
        fsm-state (:execution/fsm-state ctx)
        projection (when (and machine fsm-state)
                     (fsm/execution-projection machine fsm-state))
        ctx' (cond-> (merge ctx projection)
               (and (= :completed (:execution/status projection))
                    (:execution/completed-with-warnings? ctx))
               (assoc :execution/status :completed-with-warnings))]
    ctx'))

(defn ^{:stratum 0} active-or-last-phase
  "Prefer the active phase, then the latest attempted phase. Legacy contexts
   without attempt identity fall back to the last recorded phase in pipeline order."
  [ctx]
  (let [phase-results (:execution/phase-results ctx)
        pipeline (:workflow/pipeline (:execution/workflow ctx))
        last-recorded-phase (some->> pipeline
                                     (map :phase)
                                     (filter #(contains? phase-results %))
                                     last)]
    (if-some [current-phase (or (:execution/current-phase ctx) (:execution/attempt-phase ctx))]
      current-phase
      last-recorded-phase)))

;------------------------------------------------------------------------------ Context operations
(defn- ^{:stratum 0} kept-options
  "OPTS as a context keeps them. Without :acting: :execution/acting is the
   context's one answer to 'who is this acting for', and a resume must not
   leave its caller's identity in :execution/opts as a second. With
   :create-pr? false, whatever OPTS say, when SNAPSHOT records
   :execution/create-pr? false. SNAPSHOT is the machine snapshot a resume
   starts from, nil when the run has none."
  [opts snapshot]
  (cond-> (dissoc opts :acting)
    (false? (:execution/create-pr? snapshot)) (assoc :create-pr? false)))

(defn- ^{:stratum 0} opts-run-id
  "Adopt the caller's run identity when opts carry one. The CLI announces a
   run id and publishes lifecycle events under it BEFORE the pipeline
   starts; minting a second UUID here forks the run's identity — in the
   2026-07-21 dogfood the phase/agent events landed under the pipeline's
   id, the lifecycle events under the CLI's, and the staleness watchdog
   false-fired on the half without heartbeats. Accepts a uuid or a
   uuid-shaped string; anything else returns nil (fresh uuid fallback), so
   non-uuid session labels never break event routing."
  [opts]
  (let [wid (:workflow-id opts)]
    (cond
      (uuid? wid)   wid
      (string? wid) (parse-uuid wid)
      :else         nil)))

(defn- ^{:stratum 0} opts-origin-id
  "The run this one continues, from opts :origin-id (a resume attempt under
   a new run id passes the original run's). A uuid or uuid-shaped string;
   anything else is nil."
  [opts]
  (let [origin (:origin-id opts)]
    (cond
      (uuid? origin)   origin
      (string? origin) (parse-uuid origin)
      :else            nil)))

(defn ^{:stratum 0} merge-metrics
  "Merge phase metrics into execution metrics.
   Nil-safe: treats nil values as 0 to prevent NPE from merge-with +.

   A phase that spent tokens without a `:cost-usd`, or that carries
   `:cost-unavailable?` itself (a rolled-up DAG run), marks the total
   `:cost-unavailable? true`. The summed `:cost-usd` then covers only the
   priced part of the run, and summaries must not show it as the run's
   measured cost.

   A phase whose LLM usage is partly unknown (`:usage-unavailable?`, or
   `:tokens-unavailable?` from a rolled-up DAG run) marks the total
   `:tokens-unavailable? true`: the summed `:tokens` is then a lower bound.
   Its cost is incomplete too unless the phase carries a `:cost-usd` the
   backend reported (Claude can report `total_cost_usd` with no usage)."
  [exec-metrics phase-metrics]
  (let [tokens (:tokens phase-metrics)
        usage-unknown? (or (true? (:usage-unavailable? phase-metrics))
                           (true? (:tokens-unavailable? phase-metrics)))
        unpriced? (or (true? (:cost-unavailable? phase-metrics))
                      (and (nil? (:cost-usd phase-metrics))
                           (or usage-unknown?
                               (and (number? tokens) (pos? tokens)))))]
    (cond-> (merge-with (fn [a b] (+ (or a 0) (or b 0)))
                        exec-metrics
                        (select-keys phase-metrics [:tokens :cost-usd :duration-ms]))
      unpriced? (assoc :cost-unavailable? true)
      usage-unknown? (assoc :tokens-unavailable? true))))

(defn- ^{:stratum 0} ->epoch-millis
  "Coerce a :execution/started-at / :execution/ended-at value to a
   long epoch-millis. Different writers use different
   representations (context.clj writes Long via
   System/currentTimeMillis; runner.clj writes java.time.Instant via
   Instant/now), and the wall-clock stamp needs to subtract them.
   That inconsistency is its own bug; coercing here keeps the stamp
   from failing on either shape — specifically:

     - nil started-at / ended-at → nil here, caller skips the stamp;
     - Instant input → unguarded subtraction would
       ClassCastException (java.time.Instant is not a Number);
     - any unrecognised type → nil, caller skips rather than
       producing nonsense."
  [t]
  (cond
    (number? t)                          (long t)
    (instance? java.time.Instant t)      (.toEpochMilli ^java.time.Instant t)
    :else                                nil))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-outcome
  "How a finished run RESULT ended, for its reports: :completed (as
   `phase/succeeded?` reads it), :cancelled or :failed."
  [result]
  (cond (phase/succeeded? result) :completed
        (cancelled? result) :cancelled
        :else :failed))

(defn ^{:stratum 1} cancellation
  "Who cancelled the run in CTX and from where, for its :workflow/cancelled
   event: as recorded at the stop, else from its control state. A missing
   record, or one N3 does not accept, reports `unrecorded-cancellation`,
   so the run's terminal event is never refused for it."
  [ctx]
  (let [recorded (or (:execution/cancellation ctx)
                     (some-> (get-in ctx [:execution/opts :control-state]) es/cancellation))]
    (if (es/valid-cancellation? recorded) recorded unrecorded-cancellation)))

(defn- ^{:stratum 1} passthrough-option-values
  [opts]
  (select-keys opts execution-passthrough-option-keys))

(defn- ^{:stratum 1} execution-option-fields
  "The context's option keys for OPTS and SNAPSHOT (`kept-options`):
   :execution/opts, and :execution/create-pr? false when those options
   turn PRs off. The second is the key `build-machine-snapshot` saves,
   since a resume replaces :execution/opts wholesale."
  [opts snapshot]
  (let [kept (kept-options opts snapshot)]
    (cond-> {:execution/opts kept}
      (false? (:create-pr? kept)) (assoc :execution/create-pr? false))))

(defn- ^{:stratum 1} execution-logger
  "The run's structured logger: the caller's :logger from opts when
   supplied, else the default human-output logger. This is the ONE
   canonical writer of :execution/logger — before it existed, no writer
   set the key at all, so every consumer guarding on it (gap-wiring's
   ledger-failure warnings, codex-pin's consultation-skipped warning,
   the phase loggers) silently dropped its best-effort warnings.

   `or`, not `(get opts :logger default)` (rule 210 exception,
   documented): the invariant is that the key is ALWAYS a usable
   logger, so an opts map carrying an explicitly nil :logger must
   still resolve to the default — `get` would adopt the nil and
   resurrect the silent-drop bug this exists to fix."
  [opts]
  (or (:logger opts) default-execution-logger))

(defn ^{:stratum 1} transition-execution
  "Apply an event to the authoritative execution machine and refresh projections."
  [ctx event]
  (if-let [machine (:execution/fsm-machine ctx)]
    (let [fsm-state (:execution/fsm-state ctx)
          next-state (fsm/transition-execution machine fsm-state event)
          next-ctx (sync-machine-projections
                    (assoc ctx :execution/fsm-state next-state))]
      (cond-> next-ctx
        (and (contains? #{:completed :failed :cancelled}
                        (:execution/status next-ctx))
             (nil? (:execution/ended-at next-ctx)))
        (assoc :execution/ended-at (System/currentTimeMillis))))
    ctx))

(defn ^{:stratum 1} transition-execution-result
  "Apply an event to the authoritative execution machine and refresh
   projections, returning a canonical FSM anomaly for state-local unknown
   events instead of throwing."
  [ctx event]
  (if-let [machine (:execution/fsm-machine ctx)]
    (let [fsm-state (:execution/fsm-state ctx)
          result (fsm/transition-execution-result machine fsm-state event)]
      (if (anomaly/anomaly? result)
        result
        (let [next-ctx (sync-machine-projections
                        (assoc ctx :execution/fsm-state result))]
          (cond-> next-ctx
            (and (contains? #{:completed :failed :cancelled}
                            (:execution/status next-ctx))
                 (nil? (:execution/ended-at next-ctx)))
            (assoc :execution/ended-at (System/currentTimeMillis))))))
    ctx))

(defn- ^{:stratum 1} stamp-wall-clock-duration
  "Overwrite :execution/metrics :duration-ms with the actual workflow
   wall-clock (`ended-at` − `started-at`). Tokens and cost still sum
   correctly across phases — those are independent per-phase resource
   consumption — but :duration-ms is the user-facing 'how long did
   this run take' answer, which under DAG parallelism and per-phase
   summing diverges from the wall-clock the user is watching.

   Pre-fix, the runner banner reported `Duration: 9.7m` for a ~50m
   wall run because :duration-ms was sum-of-phases — an aggregate
   that means little when phases run in parallel and even less when
   sub-workflow duration didn't propagate. Post-fix, banner shows
   wall-clock; sum-of-phases is recoverable from the per-phase
   results if a future analysis ever needs it."
  [ctx]
  (let [started-at (->epoch-millis (:execution/started-at ctx))
        ended-at   (->epoch-millis (:execution/ended-at ctx))]
    (if (and started-at ended-at)
      (assoc-in ctx [:execution/metrics :duration-ms]
                (max 0 (- ended-at started-at)))
      ctx)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-context
  "Create initial execution context.

   A resume that has a machine snapshot and no phase results starts a new
   machine here. OPTS' :resume-machine-snapshot still turns PRs off when
   it records :execution/create-pr? false (`kept-options`).

   Arguments:
   - workflow: Workflow configuration
   - input: Input data for the workflow
   - opts: Execution options (including :llm-backend, :artifact-store,
           callbacks, optionally :workflow-id — the caller's run id,
           adopted as :execution/id so one run has one identity —
           optionally :logger, adopted as :execution/logger, and
           optionally :resume-phase-results: a resume with no FSM
           snapshot, such as an `mf resume --from-phase` rewind, starts
           holding the checkpointed results of the phases already done.
           The caller passes only checkpointed results, never the
           telemetry rebuilt from events, which no phase can build on)

   Returns execution context map with FSM state initialized."
  [workflow input opts]
  (let [execution-machine (fsm/compile-execution-machine workflow)
        fsm-state (let [initial-state (fsm/initialize-execution execution-machine)]
                    (fsm/start-execution execution-machine initial-state))
        checkpoint-root (checkpoint-paths/resolve-checkpoint-root opts)
        run-id (or (opts-run-id opts) (random-uuid))]
    (sync-machine-projections
     (merge
      {:execution/id run-id
       ;; The run's lineage: its own id, or the run a resume attempt
       ;; continues. Effects keyed on it outlive attempt ids.
       :execution/origin-id (or (opts-origin-id opts) run-id)
       :execution/workflow workflow
       :execution/workflow-id (:workflow/id workflow)
       :execution/workflow-version (:workflow/version workflow)
       :execution/fsm-machine execution-machine
       :execution/fsm-state fsm-state
       :execution/input input
       :execution/artifacts []
       :execution/errors []  ; DEPRECATED: Use :execution/response-chain instead
       :execution/response-chain (response/create (:workflow/id workflow))
       :execution/phase-results (into {} (:resume-phase-results opts))
       :execution/output nil
       :execution/metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}
       :execution/started-at (System/currentTimeMillis)
       ;; Established once, at the boundary that started this run. A
       ;; first-class execution key rather than something read back off
       ;; :execution/opts, because opts is replaced wholesale on resume.
       :execution/acting (:acting opts)
       :execution/checkpoint-root checkpoint-root
       :execution/judge-verdicts (atom {})
       :execution/logger (execution-logger opts)}
      (execution-option-fields opts (:resume-machine-snapshot opts))
      ;; Merge opts into top-level context so :llm-backend is accessible to agents
      (passthrough-option-values opts)))))

(defn ^{:stratum 2} restore-context
  "Restore execution context from a durable machine snapshot and phase checkpoints.

   A snapshot that records :execution/create-pr? false puts :create-pr?
   false in the restored context's options, whatever OPTS say, on a
   terminal reset too (`kept-options`). A snapshot without the key leaves
   the choice to OPTS."
  [workflow input machine-snapshot phase-results opts]
  (let [execution-machine (fsm/compile-execution-machine workflow)
        machine-snapshot (cond-> machine-snapshot
                           (:resume-reset-terminal? opts)
                           (reset-terminal-snapshot-fields workflow))
        fsm-state (if (:resume-reset-terminal? opts)
                    (->> (fsm/initialize-execution execution-machine)
                         (fsm/start-execution execution-machine))
                    (:execution/fsm-state machine-snapshot))
        checkpoint-root (checkpoint-paths/resolve-checkpoint-root
                         (merge opts machine-snapshot))]
    (sync-machine-projections
     (merge
      machine-snapshot
      {:execution/workflow workflow
       :execution/workflow-id (:workflow/id workflow)
       :execution/workflow-version (:workflow/version workflow)
       :execution/fsm-machine execution-machine
       :execution/fsm-state fsm-state
       :execution/input (get machine-snapshot :execution/input input)
       :execution/origin-id (or (:execution/origin-id machine-snapshot)
                                (opts-origin-id opts)
                                (:execution/id machine-snapshot))
       :execution/phase-results phase-results
       ;; From the SNAPSHOT, never from `opts`. A resumed run is still
       ;; acting under the authority it was started with; taking this
       ;; from the resuming invocation would reattribute the run to
       ;; whoever resumed it. Stated explicitly so a later edit cannot
       ;; reintroduce that by treating acting like the other opts below.
       :execution/acting (:execution/acting machine-snapshot)
       :execution/checkpoint-root checkpoint-root
       :execution/judge-verdicts (atom {})
       :execution/logger (execution-logger opts)}
      (execution-option-fields opts machine-snapshot)
      (passthrough-option-values opts)))))

(defn ^{:stratum 2} transition-to-completed
  "Transition workflow to completed state using FSM. Stamps
   :execution/ended-at and overwrites :execution/metrics
   :duration-ms with the wall-clock so the runner banner reflects
   how long the run actually took (not sum-of-phases under
   parallelism)."
  [ctx]
  (-> (if (:execution/fsm-machine ctx)
        (transition-execution ctx :complete)
        (assoc ctx :execution/status :completed))
      (assoc :execution/ended-at (System/currentTimeMillis))
      stamp-wall-clock-duration))

(defn ^{:stratum 2} transition-to-cancelled
  "End the run :cancelled (N2 §2.2), a terminal state apart from :failed,
   with the same ended-at and wall-clock duration stamps as the other
   terminal transitions. Records who cancelled it, from the run's control
   state, as :execution/cancellation.

   A run whose stopped phase already sent the machine to :cancelled keeps
   that state. A run that completed or failed before the stop keeps its
   outcome: the stop does not rewrite a terminal state. One parked in a
   state with no :cancel transition is marked :cancelled directly, as
   `transition-to-failed` does for :fail."
  [ctx]
  (let [status (:execution/status ctx)]
    (if (contains? #{:completed :completed-with-warnings :failed} status)
      ctx
      (-> (cond
            (cancelled? ctx) ctx
            (:execution/fsm-machine ctx)
            (let [result (transition-execution-result ctx :cancel)]
              (if (anomaly/anomaly? result)
                (assoc ctx :execution/status :cancelled)
                result))
            :else (assoc ctx :execution/status :cancelled))
          (assoc :execution/cancellation (cancellation ctx))
          (update :execution/ended-at #(or % (System/currentTimeMillis)))
          stamp-wall-clock-duration))))

(defn ^{:stratum 2} transition-to-failed
  "Transition workflow to failed state using FSM. Same wall-clock
   duration semantics as transition-to-completed — duration is
   reported even on failure so the user can see how long the run
   ran before failing.

   `:fail` is valid from `:running`, but a resumed run can be parked in a
   phase state (e.g. `:phase-1-verify`) that defines no `:fail`
   transition. Routing through the throwing `transition-execution` there
   raises `:anomalies/fsm-unknown-event`, which SHADOWS the real error
   that triggered this failure (the workflow-resume-fsm-advance defect:
   the generic error path fed the machine an event no phase state
   accepts, masking the original resume error). Use the non-throwing
   result variant; when `:fail` is unknown at the current state, mark the
   run failed directly so it still terminates and the original error
   surfaces instead of a spurious FSM anomaly."
  [ctx]
  (-> (if (:execution/fsm-machine ctx)
        (let [result (transition-execution-result ctx :fail)]
          (if (anomaly/anomaly? result)
            (assoc ctx :execution/status :failed)
            result))
        (assoc ctx :execution/status :failed))
      (assoc :execution/ended-at (System/currentTimeMillis))
      stamp-wall-clock-duration))
