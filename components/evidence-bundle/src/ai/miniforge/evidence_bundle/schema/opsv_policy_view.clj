;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.schema.opsv-policy-view
  (:require [ai.miniforge.event-stream.interface.opsv :as event]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ServiceLookup
  [:tuple [:and :string [:fn #(not (str/blank? %))]] sequential?])

(def ^{:stratum 0} ExperimentPlan event/RetainedExperimentPlanned)

(comment ExperimentPlan)
