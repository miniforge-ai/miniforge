;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.dependency-feed
  "Validate the terminal event and consume only committed dependency inputs."
  (:require [ai.miniforge.failure-classifier.interface :as failure]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} incident
  "Only canonical attribution on the failed event enters the rolling window."
  [{facts :failure/attribution ts :event/timestamp id :event/id fc :failure/class}]
  (when (and (uuid? id) (inst? ts) (failure/valid-failure-class? fc))
    (when-let [cause (failure/attribution facts)]
      (assoc cause :event/id id :failure/class fc :timestamp ts :dependency/observed-at ts))))

(defn- ^{:stratum 0} remove-batch
  "Retention may prune a prefix during computation. Match by id, never by offset."
  [store batch k]
  (if-let [items (seq (get batch k))]
    (let [ids (into #{} (map :event/id) items)]
      (update store k (partial filterv #(not (contains? ids (:event/id %))))))
    store))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acknowledge!
  "Leave the SLI vectors and signals appended during this cycle alone."
  [store batch]
  (when (or (seq (:dependency/incidents batch)) (seq (:dependency/recoveries batch)))
    (swap! store #(-> %
                      (remove-batch batch :dependency/incidents)
                      (remove-batch batch :dependency/recoveries)))))

(comment ::dependency-feed)
