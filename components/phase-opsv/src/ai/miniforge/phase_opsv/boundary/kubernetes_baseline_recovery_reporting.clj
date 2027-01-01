;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-baseline-recovery-reporting
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-environment-comparison-reporting :as reporting]
            [ai.miniforge.phase-opsv.kubernetes-baseline-recovery :as model]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} publish! [ctx input admitted original observed material]
  (reporting/publish! model/compare-original ctx input admitted original observed material))
