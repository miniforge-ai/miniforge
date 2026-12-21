;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-resume.completion
  "Preserve event and manifest order when deriving the completed prefix."
  (:require [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} phase-result-status
  [phase-result]
  (or (:status phase-result)
      (:phase/status phase-result)
      (:outcome phase-result)
      (:phase/outcome phase-result)
      (get-in phase-result [:result :status])
      (get-in phase-result [:phase/result :status])))

(defn- ^{:stratum 0} checkpoint-phase-order
  [checkpoint-data phase-results]
  (let [manifest-order (get-in checkpoint-data [:manifest :workflow/phases-completed])]
    (vec (concat manifest-order
                 (remove (set manifest-order) (keys phase-results))))))

(defn- ^{:stratum 0} event-phase-order
  [events]
  (->> events
       (filter #(= :workflow/phase-completed (:event/type %)))
       (map :workflow/phase)
       distinct
       vec))

(defn- ^{:stratum 0} review-blocked? [policy phase result]
  (and (= :review phase)
       (contains? (:blocking-review-decisions policy)
                  (response/review-decision (response/phase-output result)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} completed? [policy results phase]
  (let [result (get results phase)]
    (and result
         (not (review-blocked? policy phase result))
         (contains? (:completed-phase-statuses policy) (phase-result-status result)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} phases [policy checkpoint-data events event-results phase-results]
  (let [recorded (filter (partial completed? policy event-results) (event-phase-order events))
        order (checkpoint-phase-order checkpoint-data phase-results)
        checkpointed (filter (partial completed? policy phase-results) order)]
    (vec (distinct (concat recorded checkpointed)))))

(comment (phases {} nil [] {} {}))
