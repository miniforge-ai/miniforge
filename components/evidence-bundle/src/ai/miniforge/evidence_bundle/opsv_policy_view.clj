;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-policy-view
  (:require [ai.miniforge.evidence-bundle.opsv-finalization-references :as references]
            [ai.miniforge.evidence-bundle.publication-validation :as publication]
            [ai.miniforge.event-stream.interface.opsv :as event]
            [clojure.string :as str]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} candidate-status [proposals verification]
  ;; N6 records one run-level verdict, not a candidate-to-verdict mapping.
  (cond
    (not= 1 (count proposals)) :proposed
    (:passed? verification) :verified
    :else :failed))

(defn- ^{:stratum 0} linked-plan? [bundle event-ids plan]
  (and (= :opsv.experiment/planned (:event/type plan))
       (contains? event-ids (:event/id plan))
       (= (:evidence-bundle/workflow-id bundle) (:workflow/id plan))
       (= (:evidence-bundle/id bundle) (:opsv/evidence-bundle-id plan))
       (= (get-in bundle [:evidence/opsv :opsv/experiment-pack-hash]) (:opsv/experiment-pack-hash plan))
       (m/validate event/ExperimentPlanned plan)))

(defn- ^{:stratum 0} valid-opsv-bundle? [bundle evidence]
  (and evidence (:valid? (publication/validate bundle)) (references/linked-artifacts? evidence)))

(defn- ^{:stratum 0} label-candidates [proposals status]
  (mapv #(assoc % :policy-candidate/status status) proposals))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} project [bundle]
  (let [evidence (:evidence/opsv bundle)]
    (when (valid-opsv-bundle? bundle evidence)
      (let [proposals (:opsv/policy-proposals evidence)
            status (candidate-status proposals (:opsv/verification evidence))
            candidates (label-candidates proposals status)]
        {:evidence-bundle/id (:evidence-bundle/id bundle)
         :evidence-bundle/workflow-id (:evidence-bundle/workflow-id bundle)
         :policy-state/current :unknown
         :policy-state/candidates candidates}))))

(defn- ^{:stratum 1} plan-targets [bundle replay]
  (let [event-ids (set (get-in bundle [:evidence/opsv :opsv/event-refs]))]
    (into #{} (comp (filter (partial linked-plan? bundle event-ids))
                    (map :opsv/targets) (distinct) (take 2)) replay)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} for-service [service bundle replay]
  (when (and (string? service) (not (str/blank? service)) (sequential? replay))
    (when-let [view (project bundle)]
      (let [targets (plan-targets bundle replay)
            {:keys [services environments]} (first targets)
            service-set (set services)]
        (when (and (= 1 (count targets)) (contains? service-set service))
          (cond-> (assoc view :policy-state/service service :policy-state/environments environments)
            (> (count service-set) 1) (update :policy-state/candidates label-candidates :proposed)))))))

(comment (candidate-status [] nil))
