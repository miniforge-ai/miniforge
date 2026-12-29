;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.workflow.runner-iteration
  "Apply dashboard control and a governed run's time limit around one
   checkpointed phase step."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.workflow.context :as ctx]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-checkpoint :as runner-checkpoint]
            [ai.miniforge.workflow.runner-defaults :as defaults]
            [ai.miniforge.workflow.runner-outcome :as outcome]
            [ai.miniforge.workflow.runner-phase-step :as phase-step]
            [ai.miniforge.workflow.runner-time-limit :as time-limit]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0} ^:private runner-logger
  (log/create-logger {:min-level :debug :output :human}))

(defn- ^{:stratum 0} apply-dashboard-stop
  "Record the stop and end the run :cancelled, not :failed (N2 §2.2)."
  [context stop-anomaly]
  (-> context
      (update :execution/errors conj
              (outcome/make-execution-error :dashboard-stop
                                            (:anomaly/message stop-anomaly)
                                            {:data (:anomaly/data stop-anomaly)}))
      (ctx/transition-to-cancelled)))

(defn- ^{:stratum 0} stop-recorded?
  "True when `context` already records a dashboard stop, as a DAG phase
   does for a cancel between batches."
  [context]
  (boolean (some #(= :dashboard-stop (:type %)) (:execution/errors context))))

(defn- ^{:stratum 0} execute-cancellable
  "Run one phase step. Its LLM calls see the run's cancel and its
   deadline: once CONTROL-STATE is stopped or CONTEXT's deadline passes, a
   streaming agent call in flight kills the agent's process tree and
   returns, and a later one ends as it starts. The phase then finishes its
   own flow, boundary persist included, and the caller records the stop or
   the timeout."
  [pipeline context callbacks control-state]
  (llm/call-with-cancel-signal #(or (boolean (:stopped @control-state))
                                    (time-limit/deadline-passed? context))
                               #(phase-step/execute-phase pipeline context callbacks
                                                          control-state)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} await-resume!
  "Block while the control state is paused and not stopped, and CONTEXT's
   deadline has not passed. A cancel sets :stopped without clearing
   :paused, so :stopped is re-read on every poll: a run paused and then
   cancelled leaves the wait and takes the stop path instead of waiting
   for a resume that may never come. A run whose deadline passes while
   paused leaves it too, and takes the timeout path: each poll's sleep is
   cut to the time left, so the wait ends at the deadline, not at the
   next poll."
  [control-state context]
  (when (:paused @control-state)
    (log/debug runner-logger :system :workflow/execution-paused
               {:message (messages/t :status/paused)})
    (while (let [{:keys [paused stopped]} @control-state]
             (and paused (not stopped) (not (time-limit/deadline-passed? context))))
      (Thread/sleep (long (time-limit/bound-wait-ms context (defaults/pause-poll-interval-ms)))))))

(defn- ^{:stratum 1} check-stopped
  "Return a dashboard-stop anomaly when the control state is stopped."
  [control-state]
  (when (:stopped @control-state)
    (log/warn runner-logger :system :workflow/execution-stopped
              {:message (messages/t :status/stopped-dashboard)
               :data {:reason :dashboard-stop}})
    (anomaly/sub-anomaly :conflict
                         :anomalies.dashboard/stop
                         (messages/t :status/stopped-control)
                         {:reason :dashboard-stop})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-single-iteration
  "Apply control and phase policy, and checkpoint the resulting context.
   A stop wins over a timeout. A governed run whose deadline has passed
   starts no phase, and one whose deadline passes during a phase fails
   with a timeout unless the phase completed the run."
  [pipeline context callbacks control-state]
  (await-resume! control-state context)
  (let [stopped-before (check-stopped control-state)
        skip-phase?   (or (some? stopped-before) (time-limit/deadline-passed? context))
        phase-context (if skip-phase?
                        context
                        (execute-cancellable pipeline context callbacks control-state))
        ;; A DAG phase can complete the run with warnings (a task's
        ;; output unavailable), which the FSM projects as its own status.
        completed?    (contains? #{:completed :completed-with-warnings}
                                 (:execution/status phase-context))
        ;; A stop during the phase is recorded once, unless the phase completed the run.
        stop-anomaly (or stopped-before
                         (when-not (or completed? (stop-recorded? phase-context))
                           (check-stopped control-state)))
        result (cond
                 stop-anomaly
                 (apply-dashboard-stop phase-context stop-anomaly)

                 (and (not completed?) (not (ctx/cancelled? phase-context))
                      (time-limit/deadline-passed? phase-context))
                 (outcome/handle-pipeline-timeout phase-context
                                                  (:execution/time-limit phase-context))

                 :else phase-context)]
    ;; A failed write is warned about and published, never thrown, so
    ;; the run goes on without that checkpoint.
    (runner-checkpoint/checkpoint! result)
    result))

(comment ::checkpointed-iteration)
