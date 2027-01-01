;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.schema.opsv-policy-view
  (:require [ai.miniforge.event-stream.interface.opsv :as event]
            [ai.miniforge.evidence-bundle.schema.semver :as semver]
            [clojure.string :as str]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} service? (m/validator [:and :string [:fn #(not (str/blank? %))]]))

(def ^{:stratum 0 :private true} supported-plan-major 1)

(def ^{:stratum 0} ExperimentPlan event/RetainedExperimentPlanned)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} valid-plan? [plan]
  (and (m/validate ExperimentPlan plan)
       (= supported-plan-major (-> plan :event/version semver/parse :core first))))

(comment (valid-plan? nil))
