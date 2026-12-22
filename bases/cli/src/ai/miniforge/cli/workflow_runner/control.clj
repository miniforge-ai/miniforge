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
(ns ai.miniforge.cli.workflow-runner.control
  "Governed control-path wiring shared by every CLI runner path
   (Phase D D-3/D-4) and by `mf operator serve`.

   A runner becomes controllable by doing two things: registering its
   in-process control handles under its workflow id, and making sure
   this process is running exactly one operator-event consumer. Every
   runner path in the CLI — spec runner, chain runner, plan executor,
   resume — needs the identical pair, so it lives here once rather than
   three-and-a-half times. `mf operator serve` runs the consumer half
   alone, so interventions are consumed while no run is active.

   Retries are left to `mf operator serve`: a runner's consumer declines
   them (and decisions on them), because a runner exits when its run
   does and a retry it launched would lose its verification with it. A
   serve that starts again finishes verifying the retries a previous one
   launched but never saw through.

   Every consuming process registers the same process handles (the
   degradation manager, the resume launcher, the policy evaluator):
   retry verbs and process-global targets are claimed by whichever
   consumer sees them first, so a consumer without them would fail
   those verbs depending on which process won.

   The meta-loop context is here too because the consumer publishes its
   lifecycle events onto that context's operator-level stream, and the
   degradation manager it owns is what safe-mode interventions act on.
   Both are process-scoped singletons: a second consumer would race the
   shared on-disk cursor and could publish a workflow's audit trail
   through the wrong stream."
  (:require
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.cli.workflow-runner.opsv-control :as opsv-control]
   [ai.miniforge.cli.workflow-runner.policy-evaluator :as policy-evaluator]
   [ai.miniforge.cli.workflow-runner.resume-launcher :as resume-launcher]
   [ai.miniforge.cli.workflow-runner.resume-records :as resume-records]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.operator.interface :as operator]
   [ai.miniforge.supervisory-state.interface :as supervisory]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private default-meta-loop-cycle-wait-ms
  "The cycle wait when [:workflow :meta-loop-cycle-wait-ms] is missing or
   not a positive integer."
  5000)

;; Process-scoped singletons
(defonce ^{:stratum 0} ^:private meta-loop-ctx
  ;; Lazily initialized by the first consuming path: a governed
  ;; workflow, or `mf operator serve`.
  ;; Uses a dedicated operator-level event stream (no workflow-id → operator.edn).
  (atom nil))

(defonce ^{:stratum 0} ^:private operator-consumer-handle
  ;; Exactly one operator-directory consumer per process. Starting one per
  ;; workflow races the shared on-disk cursor and can publish a target
  ;; workflow's audit trail through the wrong workflow stream.
  (atom nil))

(defonce ^{:stratum 0} ^:private exit-hook-installed?
  ;; One exit hook per process, installed with the first consumer. It
  ;; stops whichever consumer is current at exit, so stopping and
  ;; restarting the consumer reuses it instead of adding another.
  (atom false))

(defn- ^{:stratum 0} create-meta-loop-ctx!
  []
  (let [operator-stream (es/create-event-stream)
        _supervisor (supervisory/attach! operator-stream)
        ;; N15-6: route routing-causality through the witness surface.
        ;; The correlator subscribes to the same stream as
        ;; supervisory-state and emits `:supervisory/automation-edge-upserted`
        ;; events; consumers (Rust core, native app) dedup on `:edge/id`.
        _correlator (correlator/attach! operator-stream)]
    (opsv-control/context operator-stream)))

(defn ^{:stratum 0} release-workflow-control!
  "Drop `workflow-id` from the live-runner registry, and this process
   from its recorded origin. Interventions aimed at it stop being
   applicable the moment the runner is gone — which is the honest
   answer, not a silent no-op — and a retry no longer takes this process
   for its live runner. Idempotent."
  [workflow-id]
  (operator/deregister-live-runner! workflow-id)
  (resume-records/release-origin! workflow-id))

(defn- ^{:stratum 0} register-process-handles!
  "Register the process-scoped handles interventions act through. Called
   by every consuming path; see the namespace doc for why. A launcher
   that cannot be built on this thread (no CLI arguments visible) leaves
   an already-registered one in place rather than clearing it."
  [ctx]
  (operator/register-degradation-manager! (:degradation-manager ctx))
  (when-let [launcher (resume-launcher/launcher)]
    (operator/register-resume-launcher! launcher))
  (operator/register-policy-evaluator! policy-evaluator/evaluate))

(defn- ^{:stratum 0} runner-accepts?
  "The ownership predicate of a runner's consumer: the process-wide one,
   without retries."
  [event]
  (and (operator/live-intervention-target? event)
       (not (operator/retry-intervention? event))))

(defn- ^{:stratum 0} resume-pending-verifications!
  "Hand every retry launched here but never seen through back to the
   verification pool."
  [ctx]
  (doseq [launch (resume-records/pending-launches)]
    (operator/verify-launched-resume! (:event-stream ctx) (:resume/intervention launch) launch)))

(defn- ^{:stratum 0} stop-held-consumer!
  "Stop the consumer `holder` holds and clear it. Idempotent.

   Takes the lock a starter holds while it creates and publishes a
   consumer, so a stop that arrives mid-start waits for the new handle
   and stops it rather than finding nil and leaving it running."
  [holder]
  (locking holder
    (when-let [handle (first (reset-vals! holder nil))]
      (operator/stop-operator-consumer! handle))))

(defn- ^{:stratum 0} stop-at-exit!
  "Run `stop!` when the process exits — a runner exits with its consumer
   running — so a retry still being verified records an outcome rather
   than staying `:dispatched`."
  [stop!]
  (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable stop!)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} meta-loop-cycle-wait-ms
  "The longest a run waits for its meta-loop cycle before it ends:
   [:workflow :meta-loop-cycle-wait-ms] from the merged config, or
   `default-meta-loop-cycle-wait-ms` when that is not a positive integer."
  []
  (let [configured (get-in (config/load-merged-config) [:workflow :meta-loop-cycle-wait-ms])]
    (if (pos-int? configured) configured default-meta-loop-cycle-wait-ms)))

(defn ^{:stratum 1} meta-loop-context!
  "The process-wide meta-loop context, created on first use."
  []
  ;; Double-checked locking. The inner `or` is NOT the outer one repeated:
  ;; the outer read is the fast path (no lock once initialized); the inner
  ;; read re-checks after acquiring the lock, because a racing thread may
  ;; have created the context in the window between the outer read
  ;; returning nil and this thread taking the lock. Without it, two first
  ;; callers would each `reset!` a distinct context (and a second
  ;; `supervisory/attach!` + `correlator/attach!` onto the stream).
  (or @meta-loop-ctx
      (locking meta-loop-ctx
        (or @meta-loop-ctx
            (reset! meta-loop-ctx (create-meta-loop-ctx!))))))

(defn- ^{:stratum 1} ensure-operator-consumer!
  [ctx accept?]
  ;; Double-checked locking (see meta-loop-context!). The inner re-check
  ;; matters more here: without it a race would `start-operator-consumer!`
  ;; twice, leaving a second poller thread orphaned — its handle
  ;; overwritten and never stopped.
  (or @operator-consumer-handle
      (locking operator-consumer-handle
        (or @operator-consumer-handle
            (let [handle (operator/start-operator-consumer!
                          {:events-dir (es/default-events-dir)
                           :stream (:event-stream ctx)
                           :apply! operator/apply-intervention!
                           :accept? accept?
                           :stream-for operator/live-intervention-stream})]
              ;; Published before the hook is installed, so the hook finds
              ;; it. Installing one throws once the JVM is shutting down;
              ;; then this consumer is stopped here, before the exception
              ;; leaves, since not every caller's cleanup stops consumers
              ;; (a runner's only deregisters itself).
              (reset! operator-consumer-handle handle)
              ;; The hook reads the holder at exit, so it also stops a
              ;; consumer started after a stop-process-control!.
              (when (compare-and-set! exit-hook-installed? false true)
                (let [installed? (volatile! false)]
                  (try
                    (stop-at-exit! (partial stop-held-consumer! operator-consumer-handle))
                    (vreset! installed? true)
                    (finally
                      (when-not @installed?
                        (reset! exit-hook-installed? false)
                        (stop-held-consumer! operator-consumer-handle))))))
              handle)))))

(defn ^{:stratum 1} stop-process-control!
  "Stop this process's operator consumer and the retry verifications it
   started (both drain; see `operator/stop-operator-consumer!`).
   Idempotent."
  []
  (stop-held-consumer! operator-consumer-handle))

;------------------------------------------------------------------------------ Layer 2

;; Consumer lifecycle
(defn ^{:stratum 2} register-opsv-run-control!
  "Bind a prepared OPSV run to this process's safe-mode stop domain.
   Use the returned control/fence in trusted PR runtime options. Stopped domains
   never reopen; safe-mode exit alone does not renew prior execution authority."
  [workflow-id authority-directory request-abort!]
  (opsv-control/register! (:opsv/supervisor (meta-loop-context!)) workflow-id
                          authority-directory request-abort!))

;; Runner registration
(defn ^{:stratum 2} register-workflow-control!
  "Make `workflow-id` controllable from the governed operator channel:
   publish this runner's control handles and guarantee the process
   consumer is polling. Call inside the runner's `try`, after every
   binding that can throw, and pair with [[release-workflow-control!]]
   in the matching `finally`. Also records the directory the run is
   started from, where a retry of it will run."
  [workflow-id control-state event-stream]
  (let [ctx (meta-loop-context!)
        handles {:control-state control-state
                 :event-stream event-stream}]
    (resume-records/record-origin! workflow-id)
    (register-process-handles! ctx)
    (operator/register-live-runner! workflow-id handles)
    (try
      (ensure-operator-consumer! ctx runner-accepts?)
      (catch Throwable e
        (operator/deregister-live-runner! workflow-id)
        (throw e)))))

(defn ^{:stratum 2} start-process-control!
  "Make this process an operator-channel consumer without a runner of its
   own (`mf operator serve`). Same context, process handles, and consumer
   options as [[register-workflow-control!]], so workflow-targeted
   pause/resume/cancel are still left to the live runner that owns them —
   except that this consumer takes retries, and resumes verifying the
   ones a previous server left `:dispatched`. It resumes them only once
   the consumer is running, and before letting go of the lock a stop
   takes: stopping the consumer is what drains the verification pool, so
   a start that fails earlier must leave no verification behind, and a
   stop must not slip in between and drain the pool before they land.
   Returns the consumer handle."
  []
  (let [ctx (meta-loop-context!)]
    (register-process-handles! ctx)
    ;; The holder's monitor is reentrant: ensure-operator-consumer! takes it
    ;; again, and stop-held-consumer! waits for it.
    (locking operator-consumer-handle
      (let [handle (ensure-operator-consumer! ctx operator/live-intervention-target?)]
        (resume-pending-verifications! ctx)
        handle))))
