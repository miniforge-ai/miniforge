;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.workflow.runner-phase-step
  "Execute a phase and apply its persistence, retry, and backend-health policy."
  (:require [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.workflow.context :as ctx]
            [ai.miniforge.workflow.dag-resilience :as resilience]
            [ai.miniforge.workflow.execution :as exec]
            [ai.miniforge.workflow.runner-defaults :as defaults]
            [ai.miniforge.workflow.runner-environment :as env]
            [ai.miniforge.workflow.runner-events :as events]
            [ai.miniforge.workflow.runner-failure-source :as failure-source]
            [ai.miniforge.workflow.runner-outcome :as outcome]
            [ai.miniforge.workflow.runner-time-limit :as time-limit]
            [ai.miniforge.workflow.stop-signal :as stop-signal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private inline-rate-limit-pattern
  "Permissive noun-form fallback (`rate limit`, `429`, `hit your
   limit`, `quota exceeded`) the central error-patterns table doesn't
   carry — those patterns are vendor-scoped or anchored on verbs
   (`exceeded`, `reached`). Both matchers union so the workflow-phase
   path catches everything either side knows."
  #"(?i)rate.?limit|429|hit your (?:\w+ )?limit|quota.?exceeded")

(defn- ^{:stratum 0} backoff-ms
  "Exponential backoff duration for retry iteration, capped."
  [retry-count]
  (let [raw (* (defaults/backoff-base-ms) (Math/pow 2 (dec retry-count)))]
    (long (min (defaults/max-backoff-ms) raw))))

(defn- ^{:stratum 0} apply-rate-limit-failure
  "Mark context as failed due to rate limiting."
  [phase-ctx error-msg]
  (-> phase-ctx
      (ctx/transition-to-failed)
      (update :execution/errors conj (outcome/make-execution-error :rate-limited error-msg))))

(defn- ^{:stratum 0} ran-phase-rate-limit-message [ran phase-context control-state]
  (when-not (or (outcome/terminal-state? phase-context) (stop-signal/stopped? control-state))
    (failure-source/rate-limit-message ran (get-in phase-context [:execution/phase-results ran]))))

(defn- ^{:stratum 0} apply-health-switch
  "Check backend health and apply switch result if needed."
  [phase-ctx]
  (let [event-stream (get-in phase-ctx [:execution/opts :event-stream])
        switch-result (events/check-backend-health-at-boundary! event-stream phase-ctx)]
    (cond-> phase-ctx
      switch-result (assoc :self-healing/backend-switch switch-result))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rate-limited?
  "True when a phase error message indicates API rate limiting.

   Union of two matchers:
   - `dag-resilience/rate-limit-in-text?` — loads per-provider patterns
     from `error-patterns/external.edn`, so the workflow-phase path
     catches the same shapes the DAG-batch resilience layer does
     (Anthropic 529, OpenAI 503 / `model overloaded`, free-text
     throttle prose, etc.).
   - `inline-rate-limit-pattern` — permissive noun-form fallback.

   Without this matcher unification a 529 in mid-implement would fall
   through to plain backoff instead of `apply-rate-limit-failure`
   (which writes a typed terminal so the workflow can be resumed
   cleanly via `mf resume`)."
  [error-msg]
  (let [s (str error-msg)]
    (boolean (or (re-find inline-rate-limit-pattern s)
                 (resilience/rate-limit-in-text? s)))))

(defn- ^{:stratum 1} apply-backoff-if-retrying!
  "Sleep with exponential backoff when a phase is being retried. A cancel
   before or during the backoff ends it at once (`stop-signal/sleep!`),
   and it ends by the run's deadline (`time-limit/bound-wait-ms`), after
   which the run fails with its timeout."
  [phase-ctx control-state]
  (let [current-phase (:execution/current-phase phase-ctx)
        retrying? (phase/retrying?
                   (get-in phase-ctx [:execution/phase-results current-phase]))
        retry-count (get-in phase-ctx [:phase :iterations] 1)]
    (when (and retrying? (> retry-count 1))
      (stop-signal/sleep! control-state
                          (time-limit/bound-wait-ms phase-ctx (backoff-ms retry-count))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-phase
  "Execute one phase; persist workspace before applying retry or health policy.
   A cancel (`control-state` stopped) before or during the retry backoff
   ends the backoff at once.

   The rate-limit check reads the error of the phase that ran
   (`runner-failure-source/rate-limit-message`), not of the phase the step
   moved to, whose entry is still its last attempt's. A step that ended the
   run keeps its outcome, and a run stopped by now is left for the caller
   to cancel: the check is skipped."
  [pipeline context callbacks control-state]
  (let [stepped (exec/execute-phase-step pipeline context callbacks
                                         ctx/merge-metrics
                                         ctx/transition-to-completed
                                         ctx/transition-to-failed)
        persisted (env/persist-workspace-at-phase-boundary! context stepped)
        phase-context (->> (env/track-unpersisted context stepped persisted)
                           (env/track-unpublished context persisted)
                           (env/track-pushed persisted))
        ran (:execution/current-phase context)
        error-message (ran-phase-rate-limit-message ran phase-context control-state)]
    (if (rate-limited? error-message)
      (apply-rate-limit-failure phase-context error-message)
      (do (apply-backoff-if-retrying! phase-context control-state)
          (apply-health-switch phase-context)))))

(comment ::phase-boundary-policy)
