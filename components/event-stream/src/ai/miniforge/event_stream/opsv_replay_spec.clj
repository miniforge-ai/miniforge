;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.opsv-replay-spec
  "Retained OPSV reader shapes; current event constructors are unchanged."
  (:require [ai.miniforge.event-stream.retained-envelope-spec :as envelope]
            [ai.miniforge.event-stream.schema :as schema]
            [ai.miniforge.event-stream.schema.opsv :as opsv]
            [ai.miniforge.event-stream.scope-catalog :as catalog]
            [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ExperimentPlanned
  "Allow nil optional envelope fields and compatible additive payload fields."
  (mu/open-schema (envelope/allow-optional-nil opsv/ExperimentPlanned)))

(def ^{:stratum 0 :private true} optional-planning-envelope-keys
  "Workflow-scoped OPSV plans need the workflow ID, but not a scope discriminator."
  (into #{:scope/type}
        (concat (envelope/optional-keys schema/EventEnvelope)
                (catalog/cross-reference-fields :workflow))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} normalize-plan
  "Use N3 nil/absence equivalence for retained plan envelopes only."
  [record]
  (if (= :opsv.experiment/planned (:event/type record))
    (envelope/omit-optional-nils optional-planning-envelope-keys record)
    record))

(comment ExperimentPlanned)
