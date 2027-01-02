;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence.summary
  "Derive workflow state and progress from terminal and phase events."
  (:require [ai.miniforge.tui-views.persistence.timeline :as timeline]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private stale-threshold-ms
  "Workflows without a terminal event and no activity for this long are :stale."
  (* 60 60 1000))  ;; 1 hour

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} derive-status
  "Derive workflow status from the event sequence.
   Accepts an optional file for age-based stale detection."
  ([events] (derive-status events nil))
  ([events file]
   (let [lifecycle (timeline/last-lifecycle-event events)
         last-event (last events)]
     (case (:event/type lifecycle)
       :workflow/completed (get lifecycle :workflow/status :success)
       :workflow/failed    :failed
       :workflow/cancelled :cancelled
       (let [active? (contains? #{:workflow/phase-completed :workflow/phase-started
                                  :agent/chunk :agent/status :workflow/started :workflow/resumed}
                                (:event/type last-event))
             stale?  (when (and active? file (.exists ^java.io.File file))
                       (> (- (System/currentTimeMillis) (.lastModified ^java.io.File file))
                          stale-threshold-ms))]
         (if stale? :stale :running))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} derive-progress
  "Estimate progress from the full event sequence."
  [events]
  (let [status (derive-status events)
        phase-completions (count (filter #(= :workflow/phase-completed (:event/type %)) events))
        last-event (last events)]
    (cond
      (#{:success :failed :cancelled :completed} status) 100
      (pos? phase-completions) (min 95 (* 20 phase-completions))
      (= :workflow/phase-started (:event/type last-event)) 40
      (#{:agent/chunk :agent/status} (:event/type last-event)) 50
      (= :workflow/started (:event/type last-event)) 10
      :else 0)))

(comment :leave-this-here)
