;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-quiescence-material)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} material
  [:native-load-quiescence :opsv-verification-report :opsv/native-load-quiescence])

(defn ^{:stratum 0} report [input admitted observed]
  (let [plan (:recovery/plan admitted)]
    {:verification/kind :native-load-quiescence
     :recovery/artifact-ref (:recovery/artifact-ref input)
     :recovery/hash (:recovery/hash admitted)
     :recovery/binding (:recovery/binding plan)
     :comparison/artifact-ref (:comparison/artifact-ref plan)
     :load/observation observed}))

(comment ::a-retained-classification-is-not-cleanup-or-whole-trial-verification)
