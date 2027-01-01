;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.interface.opsv-policy
  "Admit external sealed bundles and positioned N3 replay before projection."
  (:require [ai.miniforge.evidence-bundle.opsv-finalization-references :as references]
            [ai.miniforge.evidence-bundle.opsv-plan-replay :as replay]
            [ai.miniforge.evidence-bundle.opsv-policy-view :as view]
            [ai.miniforge.evidence-bundle.publication-validation :as publication]
            [ai.miniforge.evidence-bundle.schema.opsv-policy-view :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sealed-opsv? [bundle]
  (let [evidence (:evidence/opsv bundle)]
    (and evidence (:valid? (publication/validate bundle)) (references/linked-artifacts? evidence))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} linked-target [bundle events]
  (when (and (sequential? events) (sealed-opsv? bundle))
    (let [plans (replay/linked-plans bundle events)]
      (when (every? schema/valid-plan? plans)
        (replay/unique-target bundle events plans)))))

(defn ^{:stratum 1} run-state [bundle]
  (when (sealed-opsv? bundle) (view/project bundle)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-services [bundle events]
  (when-let [target (linked-target bundle events)]
    (into [] (filter schema/service?) (sort (distinct (:services target))))))

(defn ^{:stratum 2} service-state [service bundle events]
  (when (schema/service? service)
    (when-let [target (linked-target bundle events)]
      (view/for-service service (view/project bundle) target))))

(comment (run-state nil))
