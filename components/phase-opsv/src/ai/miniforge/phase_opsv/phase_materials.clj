;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.phase-materials
  "Select ordered [material-kind artifact-type content-key] descriptors for publication.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} proposal-material
  [:policy :operational-policy-proposal :opsv/operational-policy])

(def ^{:stratum 0} verification-environment-material
  [:verification-environment :opsv-verification-report :opsv/verification-environment])

(def ^{:stratum 0 :private true} legacy-types
  {:experiment-pack :manifest
   :policy :manifest
   :metric-snapshot :telemetry
   :verification-measurements :telemetry
   :verification :review})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unbound-type?
  "Before type-bound identities, migrated kinds could only carry their original tag."
  [kind actual]
  (and (keyword? actual) (= actual (get legacy-types kind actual))))

(defn ^{:stratum 1} retained-type?
  "Accept the previous writer's exact tag for this kind when resuming an unsealed run."
  [kind expected actual]
  (and (keyword? actual) (or (= expected actual) (= (get legacy-types kind) actual))))

(def ^{:stratum 1 :private true} by-phase
  {:opsv/discover [[:experiment-pack :experiment-pack :opsv/experiment-pack]]
   :opsv/execute [[:metric-snapshot :opsv-metric-snapshot :opsv/ramp-steps]]
   :opsv/converge [[:convergence :review :opsv/convergence-result]]
   :opsv/synthesize [proposal-material]
   :opsv/verify [proposal-material
                 [:verification :opsv-verification-report :opsv/verification-result]
                 [:verification-measurements :opsv-metric-snapshot :opsv/verification-run]]
   :opsv/actuate [[:actuation :review :opsv/actuation-record]]})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} select-materials [phase-key output]
  (cond-> (get by-phase phase-key [])
    (and (= :opsv/verify phase-key) (contains? output :opsv/verification-environment))
    (conj verification-environment-material)
    (and (= :opsv/actuate phase-key) (contains? output :opsv/effect-transactions))
    (conj [:effect-transactions :review :opsv/effect-transactions])
    (and (= :opsv/actuate phase-key) (contains? output :opsv/phase-failure))
    (conj [:actuation-failure :review :opsv/phase-failure])))

(comment (select-materials :opsv/verify {}))
