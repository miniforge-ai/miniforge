;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-candidate-verification-schema
  (:require [ai.miniforge.phase-opsv.kubernetes-baseline-recovery-schema :as baseline]
            [ai.miniforge.phase-opsv.retained-preparation-schema :as retained]
            [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Input
  (-> baseline/Input
      (mu/dissoc :restoration/provider)
      (mu/assoc :trial/provider :map)))

(def ^{:stratum 0} material
  [:native-candidate-environment :opsv-verification-report :opsv/native-candidate-environment])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Arguments [:tuple retained/Context Input])
