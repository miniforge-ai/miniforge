;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-candidate-verification
  "API surface class 1: original-bound candidate environment proof, not SLO or recovery success."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-environment-verification :as verification]
            [ai.miniforge.phase-opsv.kubernetes-candidate-comparison :as comparison]
            [ai.miniforge.phase-opsv.kubernetes-candidate-verification-schema :as schema]
            [ai.miniforge.phase-opsv.kubernetes-environment-verification :as kind]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} definition
  (kind/definition schema/Arguments
    :stage :candidate
    :provider-key :trial/provider
    :compare comparison/compare-observation
    :material schema/material
    :refusal-key :verification/native-candidate-refused))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verify! [ctx input]
  (verification/verify! definition ctx input))
