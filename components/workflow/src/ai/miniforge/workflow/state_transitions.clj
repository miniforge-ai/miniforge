;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.state-transitions
  "Phase transition tables; guard order and accounting remain explicit data."
  (:require [ai.miniforge.workflow.state-reachability :as reachability]
            [ai.miniforge.workflow.state-targets :as targets]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} can-return?
  "True when a run redirected to TARGET can reach STATE-ID again."
  [graph target state-id]
  (contains? (reachability/bfs-reachable-states graph target) state-id))

(defn- ^{:stratum 0} redirect-branches
  "The branches a failure takes when it is not retried. A terminal verdict and
   the redirect budget stop a run from going back; a redirect that cannot come
   back, such as to a final undo phase, always runs."
  [target returns?]
  (if returns?
    [{:target :failed :guard :verdict/terminal?}
     {:target :failed :guard :budget/redirects-spent? :actions [:redirect/mark-spent]}
     {:target target :actions [:redirect/inc-count]}
     {:target :failed}]
    [{:target (or target :failed)}]))

(defn ^{:stratum 0} paused-state [{:keys [state-id paused-state-id]}]
  [paused-state-id {:on {:resume state-id
                         :cancel :cancelled
                         :fail :failed
                         :complete :completed}}])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} failure-transition
  "Every phase's failure is guarded, whatever its name: a company's own phase
   gets the same infrastructure retry and redirect limit as a built-in one."
  [entries graph {:keys [state-id] :as entry}]
  (let [target (targets/redirect-target entries entry)]
    (into [{:target state-id :guard :verdict/infra-retriable? :actions [:infra/inc-count]}]
          (redirect-branches target (can-return? graph target state-id)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} phase-state
  "ENTRY's state id and transitions. GRAPH is the phase graph of ENTRIES."
  [entries graph {:keys [state-id paused-state-id] :as entry}]
  (let [success (targets/success-target entries entry)
        failure (failure-transition entries graph entry)]
    [state-id {:on {:phase/retry state-id
                    :phase/succeed success
                    :phase/fail failure
                    :pause paused-state-id
                    :cancel :cancelled
                    :fail :failed
                    :complete :completed}}]))

(comment ::phase-transition-language)
