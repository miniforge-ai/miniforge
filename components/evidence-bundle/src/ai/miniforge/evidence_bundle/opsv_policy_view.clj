;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-policy-view)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} candidate-status [proposals verification]
  ;; N6 records one run-level verdict, not a candidate-to-verdict mapping.
  (cond
    (not= 1 (count proposals)) :proposed
    (:passed? verification) :verified
    :else :failed))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} project [bundle evidence]
  (let [proposals (:opsv/policy-proposals evidence)
        status (candidate-status proposals (:opsv/verification evidence))
        candidates (mapv #(assoc % :policy-candidate/status status) proposals)]
    {:evidence-bundle/id (:evidence-bundle/id bundle)
     :evidence-bundle/workflow-id (:evidence-bundle/workflow-id bundle)
     :policy-state/current :unknown
     :policy-state/candidates candidates}))

(comment (candidate-status [] nil))
