;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-baseline-recovery
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.environment-comparison-failure :as failure]
            [ai.miniforge.phase-opsv.verification-environment :as comparison]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} desired-count [observation]
  (get-in observation [:environment/raw-observations :kubernetes/verification :kubernetes/source
                       :kubernetes/inventory :kubernetes/deployment "spec" "replicas"]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} compare-original [pin original observed]
  ;; Population bounds allow replacement/churn, not leaving the candidate's desired count applied.
  (cond
    (anomaly/anomaly? observed) observed
    (not= (desired-count original) (desired-count observed))
    (failure/mismatch :baseline-desired-replicas-mismatch (desired-count original) (desired-count observed))
    :else (comparison/compare-observation pin (:comparison/hash pin) :rollback observed)))

(comment ::rollback-compares-original-desired-count-before-population-invariants)
