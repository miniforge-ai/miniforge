;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-policy-view
  "Label an admitted N6 run view without claiming a deployed policy.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} candidate-status [proposals verification]
  ;; N6 records one run-level verdict, not a candidate-to-verdict mapping.
  (cond
    (not= 1 (count proposals)) :proposed
    (:passed? verification) :verified
    :else :failed))

(defn- ^{:stratum 0} label-candidates [proposals status]
  (mapv #(assoc % :policy-candidate/status status) proposals))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} project [bundle]
  (let [{:opsv/keys [policy-proposals verification]} (:evidence/opsv bundle)
        status (candidate-status policy-proposals verification)]
    {:evidence-bundle/id (:evidence-bundle/id bundle)
     :evidence-bundle/workflow-id (:evidence-bundle/workflow-id bundle)
     :policy-state/current :unknown
     :policy-state/candidates (label-candidates policy-proposals status)}))

(defn ^{:stratum 1} for-service [service view targets]
  (let [{:keys [services environments]} (first targets)
        service-set (set services)]
    (when (and (= 1 (count targets)) (contains? service-set service))
      (cond-> (assoc view :policy-state/service service :policy-state/environments environments)
        (> (count service-set) 1) (update :policy-state/candidates label-candidates :proposed)))))

(comment (candidate-status [] nil))
