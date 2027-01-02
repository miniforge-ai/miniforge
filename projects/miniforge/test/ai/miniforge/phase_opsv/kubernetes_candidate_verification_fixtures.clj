;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-candidate-verification-fixtures
  (:require [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-capture-test-support :as wire]
            [ai.miniforge.phase-opsv.kubernetes-inventory-fixtures :as inventory]
            [ai.miniforge.phase-opsv.kubernetes-replica-request-fixtures :as replicas]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-fixtures :as trial]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} added-replica [pod ordinal]
  (-> pod
      (assoc-in ["metadata" "uid"] (str "candidate-pod-uid-" ordinal))
      (assoc-in ["metadata" "name"] (str "catalog-added-" ordinal))))

(defn- ^{:stratum 0} scale-owner [owner extra replica-set]
  (if (= owner (get-in replica-set ["metadata" "uid"]))
    (update-in replica-set ["spec" "replicas"] + extra)
    replica-set))

(defn ^{:stratum 0} replacement-routes [routes]
  (-> routes
      (assoc-in [inventory/pods-path "items" 0 "metadata" "uid"] "replacement-uid")
      (assoc-in [inventory/pods-path "items" 0 "metadata" "name"] "replacement-name")))

(defn ^{:stratum 0} verify [{:keys [ctx candidate/input]} routes]
  (let [calls (atom [])]
    (with-redefs [transport/start! (partial wire/reply! routes calls) transport/response-fields identity]
      [(phase/verify-kubernetes-candidate-environment! ctx input) @calls])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} population-routes [routes desired]
  (let [pods (get-in routes [inventory/pods-path "items"])
        owner (get-in (first pods) ["metadata" "ownerReferences" 0 "uid"])
        extra (- desired (count pods))
        added (mapv (partial added-replica (first pods)) (range (count pods) desired))]
    (-> routes
        (assoc-in [inventory/deployment-path "spec" "replicas"] desired)
        (update-in [inventory/replica-sets-path "items"] (partial mapv (partial scale-owner owner extra)))
        (update-in [inventory/pods-path "items"] into added))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} upper-bound-routes [fixture]
  (let [maximum (get-in fixture [:input :load :request :comparison/pin :comparison/contract
                                 :comparison/replica-contract :candidate :replicas/max-count])]
    (population-routes (:trial/routes fixture) maximum)))

(defn ^{:stratum 2} with-input [f]
  (trial/with-input
    #(f (assoc % :candidate/input (dissoc (:trial/request %) :effect/id :replicas/count)
               :candidate/routes (population-routes (:trial/routes %) replicas/trial-count)))))
