;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-run-detail
  "Navigation data for an admitted service and its sealed run, not live provider state.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} run-fields
  [:opsv/experiment-pack-id :opsv/experiment-pack-hash :opsv/experiment-pack-artifact-id
   :opsv/event-refs :opsv/artifact-refs :opsv/diff-artifact-refs :opsv/convergence-iterations])

(defn- ^{:stratum 0} candidate [proposal]
  (select-keys proposal [:artifact-id :policy-hash :policy-candidate/status]))

(defn- ^{:stratum 0} criterion [evaluation]
  (select-keys evaluation [:criterion/id :criterion/passed? :criterion/reason-code]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verification [result]
  (-> (select-keys result [:passed? :confidence :criteria-evaluation])
      (update :criteria-evaluation (partial mapv criterion))))

(defn- ^{:stratum 1} policy [state]
  (-> (select-keys state [:policy-state/service :policy-state/environments :policy-state/current])
      (assoc :policy-state/candidates (mapv candidate (:policy-state/candidates state)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} project [state section]
  (let [linkage (select-keys state [:evidence-bundle/id :evidence-bundle/workflow-id])
        run (merge linkage (select-keys section run-fields))]
    {:service (policy state)
     :run (assoc run :opsv/verification (verification (:opsv/verification section)))}))
