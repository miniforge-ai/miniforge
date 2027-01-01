;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-baseline-recovery
  "API surface class 1: fresh retained-original verification, not recovery execution or whole-trial success."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-environment-verification :as verification]
            [ai.miniforge.phase-opsv.kubernetes-baseline-recovery :as model]
            [ai.miniforge.phase-opsv.kubernetes-baseline-recovery-schema :as schema]
            [ai.miniforge.phase-opsv.kubernetes-environment-verification :as kind]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} definition
  (kind/definition schema/Arguments
    :stage :rollback
    :provider-key :restoration/provider
    :compare model/compare-original
    :material schema/material
    :refusal-key :recovery/baseline-verification-refused))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verify! [ctx input]
  (verification/verify! definition ctx input))
