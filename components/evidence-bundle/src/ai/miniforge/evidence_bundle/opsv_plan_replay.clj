;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-plan-replay
  "Select planned targets only from a coherent, retained N3 replay."
  (:require [ai.miniforge.evidence-bundle.schema.phase-linkage :as linkage]
            [ai.miniforge.evidence-bundle.schema.semver :as semver]
            [ai.miniforge.event-stream.interface.opsv :as event]
            [malli.core :as m]
            [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} supported-plan-major 1)

(def ^{:private true :stratum 0} plan-reader
  "Compatible N3 minor versions may add optional fields, including nested ones."
  (mu/open-schema event/ExperimentPlanned))

(defn- ^{:stratum 0} planned? [record] (= :opsv.experiment/planned (:event/type record)))

(defn- ^{:stratum 0} projected-targets [plan]
  (select-keys (:opsv/targets plan) [:services :environments]))

(defn- ^{:stratum 0} one-record [copies]
  (let [[record conflicting] (take 2 (distinct copies))]
    (when-not conflicting record)))

(defn- ^{:stratum 0} workflow-link [bundle]
  (first (filter (partial linkage/workflow-link? (:evidence-bundle/workflow-id bundle))
                 (:evidence/event-links bundle))))

(defn- ^{:stratum 0} in-workflow? [workflow-id link {:keys [workflow/id scope/type event/sequence-number]}]
  (and (= workflow-id id)
       (some? link)
       (or (nil? type) (= :workflow type))
       (nat-int? sequence-number)
       (<= (:event-links/from-sequence link) sequence-number (:event-links/to-sequence link))))

(defn- ^{:stratum 0} remember-position [positions {:event/keys [id sequence-number]}]
  (if-let [occupant (get positions sequence-number)]
    (if (= occupant id) positions (reduced nil))
    (assoc positions sequence-number id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} unambiguous-positions? [bundle link replay]
  (let [workflow-id (:evidence-bundle/workflow-id bundle)
        positioned-records (filter #(and (uuid? (:event/id %))
                                         (or (planned? %) (= :workflow (:scope/type %)))
                                         (in-workflow? workflow-id link %)) replay)]
    (some? (reduce remember-position {} positioned-records))))

(defn- ^{:stratum 1} valid-plan? [bundle link plan]
  (and (m/validate plan-reader plan)
       (= supported-plan-major (-> plan :event/version semver/parse :core first))
       (= (:evidence-bundle/id bundle) (:opsv/evidence-bundle-id plan))
       (in-workflow? (:evidence-bundle/workflow-id bundle) link plan)))

(defn- ^{:stratum 1} plan-copies [bundle replay]
  (let [ids (set (get-in bundle [:evidence/opsv :opsv/event-refs]))]
    (->> replay
         (filter #(contains? ids (:event/id %)))
         (group-by :event/id)
         vals
         (filter (partial some planned?)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} targets [bundle replay]
  (let [plans (mapv one-record (plan-copies bundle replay))
        link (workflow-link bundle)
        pack (get-in bundle [:evidence/opsv :opsv/experiment-pack-hash])]
    (when (and (unambiguous-positions? bundle link replay)
               (every? (partial valid-plan? bundle link) plans))
      (into #{} (comp (filter #(= pack (:opsv/experiment-pack-hash %)))
                      (map projected-targets) (distinct) (take 2)) plans))))

(comment (targets {} []))
