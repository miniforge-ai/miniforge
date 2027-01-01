;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-plan-replay
  "Select planned targets only from a coherent, retained N3 replay."
  (:require [ai.miniforge.evidence-bundle.schema.phase-linkage :as linkage]
            [ai.miniforge.event-stream.interface.opsv :as events]
            [ai.miniforge.event-stream.interface.retained-scope :as retained]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} planned? [record] (= :opsv.experiment/planned (:event/type record)))

(defn- ^{:stratum 0} projected-targets [plan]
  (select-keys (:opsv/targets plan) [:services :environments]))

(defn- ^{:stratum 0} one-record [copies]
  (let [[record conflicting] (into [] (comp (map events/normalize-retained-plan) (distinct) (take 2)) copies)]
    (when-not conflicting record)))

(defn- ^{:stratum 0} workflow-link [bundle]
  (first (filter (partial linkage/workflow-link? (:evidence-bundle/workflow-id bundle))
                 (:evidence/event-links bundle))))

(defn- ^{:stratum 0} in-workflow? [workflow-id link {:event/keys [sequence-number] :as record}]
  (and (some? link)
       (nat-int? sequence-number)
       (<= (:event-links/from-sequence link) sequence-number (:event-links/to-sequence link))
       (= workflow-id (retained/workflow-id record))))

(defn- ^{:stratum 0} remember-position [positions {:event/keys [id sequence-number]}]
  (if-let [occupant (get positions sequence-number)]
    (if (= occupant id) positions (reduced nil))
    (assoc positions sequence-number id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} unambiguous-positions? [bundle link replay]
  (let [workflow-id (:evidence-bundle/workflow-id bundle)
        positioned-records (filter #(and (uuid? (:event/id %))
                                         (in-workflow? workflow-id link %)) replay)]
    (some? (reduce remember-position {} positioned-records))))

(defn- ^{:stratum 1} matches-lineage? [bundle link plan]
  (and (= (:evidence-bundle/id bundle) (:opsv/evidence-bundle-id plan))
       (in-workflow? (:evidence-bundle/workflow-id bundle) link plan)))

(defn ^{:stratum 1} linked-plans
  "Select cited planning records. Preserve a conflicting event identity as nil
   so the reader rejects it, rather than silently choosing either copy."
  [bundle replay]
  (let [ids (set (get-in bundle [:evidence/opsv :opsv/event-refs]))]
    (->> replay
         (filter #(contains? ids (:event/id %)))
         (group-by :event/id)
         vals
         (filter (partial some planned?))
         (mapv one-record))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} unique-target [bundle replay plans]
  (let [link (workflow-link bundle)
        pack (get-in bundle [:evidence/opsv :opsv/experiment-pack-hash])]
    (when (and (unambiguous-positions? bundle link replay)
               (every? (partial matches-lineage? bundle link) plans))
      (let [matches (comp (filter #(= pack (:opsv/experiment-pack-hash %)))
                          (map projected-targets) (distinct) (take 2))
            [target conflict] (into [] matches plans)]
        (when-not conflict target)))))

(comment (unique-target {} [] []))
