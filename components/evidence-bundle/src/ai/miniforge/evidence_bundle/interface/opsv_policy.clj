;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.interface.opsv-policy
  "Admit external sealed bundles and positioned N3 replay before projection."
  (:require [ai.miniforge.evidence-bundle.opsv-finalization-references :as references]
            [ai.miniforge.evidence-bundle.opsv-plan-replay :as replay]
            [ai.miniforge.evidence-bundle.opsv-policy-view :as view]
            [ai.miniforge.evidence-bundle.publication-validation :as publication]
            [ai.miniforge.evidence-bundle.schema.opsv-policy-view :as schema]
            [ai.miniforge.evidence-bundle.schema.semver :as semver]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} supported-plan-major 1)

(defn- ^{:stratum 0} sealed-opsv? [bundle]
  (let [evidence (:evidence/opsv bundle)]
    (and evidence (:valid? (publication/validate bundle)) (references/linked-artifacts? evidence))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} valid-plan? [plan]
  (and (m/validate schema/ExperimentPlan plan)
       (= supported-plan-major (-> plan :event/version semver/parse :core first))))

(defn ^{:stratum 1} run-state [bundle]
  (when (sealed-opsv? bundle) (view/project bundle)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} service-state [service bundle events]
  (when (and (m/validate schema/ServiceLookup [service events]) (sealed-opsv? bundle))
    (let [plans (replay/linked-plans bundle events)]
      (when (every? valid-plan? plans)
        (view/for-service service (view/project bundle) (replay/targets bundle events plans))))))

(comment (run-state nil))
