;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-candidate-comparison
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.verification-environment :as comparison]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} compare-observation [pin _original observed]
  (if (anomaly/anomaly? observed)
    observed
    (comparison/compare-observation pin (:comparison/hash pin) :candidate observed)))
