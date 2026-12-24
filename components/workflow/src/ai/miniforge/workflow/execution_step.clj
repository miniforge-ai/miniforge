;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.execution-step
  "Advance a selected phase only after its boundary callbacks accept the operation
   and its gate decision, when it has one, was acknowledged."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase.interface.gate :as phase-gate]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.execution-dag :as dag]
            [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
            [ai.miniforge.workflow.execution-transition :as transition]
            [ai.miniforge.workflow.governed-host-reads :as host-reads]
            [ai.miniforge.workflow.runner-outcome :as outcome]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invoke [callback & args]
  (when callback (apply callback args)))

(defn- ^{:stratum 0} active-context [context interceptor]
  (-> context
      (dissoc :execution/report-progress!)
      (assoc :execution/current-phase (get-in interceptor [:config :phase]))))

(defn- ^{:stratum 0} phase-context [callbacks context interceptor]
  (if-let [prepare (:phase-context callbacks)]
    (prepare context interceptor)
    context))

(defn- ^{:stratum 0} recorded-result
  "A phase its gates failed (denied, or the decision was not acknowledged) is
   recorded and transitioned as :failed whatever status :enter or :leave left:
   :completed from a :leave that recomputed it, or :running from an
   interceptor with no :leave. It cannot advance, and a resume re-runs it.
   :retrying is kept: an in-phase retry does not advance, and the gates run
   again on the next attempt. Its output and decision envelope are kept."
  [result]
  (cond-> result
    (and (phase-gate/gate-failed? result) (not (phase/retrying? result)))
    (assoc :status :failed)))

(defn- ^{:stratum 0} refused [context boundary failure fail]
  (let [message (:message (response/anomaly->event-data failure))
        data {:phase (:execution/current-phase context)
              :boundary boundary :anomaly failure}
        error (outcome/make-execution-error :phase-callback-failed message data)]
    (-> context (update :execution/errors conj error) fail)))

(defn- ^{:stratum 0} refused-host-read
  "CONTEXT failed on a governed run's phase the guard refuses
   (`governed-host-reads/refusal`): nothing of the phase runs, the run ends
   rather than redirecting to another phase, and `:execution/governed-refusal`
   tells the phase-boundary persist there is nothing to commit or push."
  [context {:keys [phase gates message]} fail]
  (-> context
      (update :execution/errors conj
              (outcome/make-execution-error :governed-host-read-refused message {:phase phase :gates gates}))
      (assoc :execution/governed-refusal {:phase phase :gates gates})
      fail))

(defn- ^{:stratum 0} advance [pipeline context interceptor result ports]
  (let [phase (:execution/current-phase context)
        complete (:complete ports)
        fail (:fail ports)]
    (or (dag/try-dag-execution context phase result pipeline complete fail)
        (let [next-context (transition/apply-phase-transition
                            context (transition/stop-aware-event
                                     context (transition/determine-phase-event (:config interceptor) result))
                            pipeline complete fail)]
          (if (dag/redirected-after-delivery? context next-context)
            (fail (dag/record-delivered-failure context phase))
            next-context)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} execute-entered
  "An unacknowledged gate decision refuses the boundary before the DAG handoff
   and the machine transition; the completion callback still observes the phase."
  [pipeline context callbacks interceptor ports]
  (let [entered (phase-context callbacks context interceptor)
        [updated lifecycle-result] (lifecycle/execute-phase-lifecycle interceptor entered)
        unacknowledged (:phase/decision-unacknowledged lifecycle-result)
        result (recorded-result lifecycle-result)
        phase (:execution/current-phase context)
        ;; The runner adds a phase's [:phase :metrics] to :execution/metrics.
        ;; The software-factory :leave fns add the same spend themselves, so
        ;; merging on top of their total counted it twice. Merge onto the
        ;; total the phase started from; a :leave changes only tokens, cost
        ;; and duration there, and the wall-clock stamp replaces duration.
        processed (lifecycle/process-phase-result
                   (assoc updated :execution/metrics (:execution/metrics entered))
                   phase result (:merge-metrics ports))
        receipt (invoke (:on-phase-complete callbacks) processed interceptor result)]
    (cond
      unacknowledged (refused processed :gate-decision unacknowledged (:fail ports))
      (anomaly/any-anomaly? receipt) (refused processed :on-phase-complete receipt (:fail ports))
      :else (advance pipeline processed interceptor result ports))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-selected
  "Nil/non-anomaly callback results retain legacy observer semantics.
   An anomaly refuses the boundary; no subsequent phase effect or transition runs.
   A governed run's phase that would read the host worktree is refused
   before its start callback, so it neither starts nor runs."
  [pipeline context callbacks interceptor ports]
  (let [active (active-context context interceptor)]
    (if-let [host-read (host-reads/refusal interceptor active)]
      (refused-host-read active host-read (:fail ports))
      (let [receipt (invoke (:on-phase-start callbacks) active interceptor)]
        (if (anomaly/any-anomaly? receipt)
          (refused active :on-phase-start receipt (:fail ports))
          (execute-entered pipeline active callbacks interceptor ports))))))

(comment ::acknowledged-phase-boundaries)
