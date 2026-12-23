;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.opsv-replay-spec
  "Retained OPSV reader shapes; current event constructors are unchanged."
  (:require [ai.miniforge.event-stream.publication-input-spec :as publication]
            [ai.miniforge.event-stream.retained-envelope-spec :as envelope]
            [ai.miniforge.event-stream.schema :as schema]
            [ai.miniforge.event-stream.schema.opsv :as opsv]
            [ai.miniforge.event-stream.scope-catalog :as catalog]
            [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} planning-scope-fields
  (into #{:scope/type} (catalog/cross-reference-fields :workflow)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} optional-planning-envelope-keys
  "Workflow-scoped OPSV plans need the workflow ID, but not a scope discriminator."
  (into planning-scope-fields (envelope/optional-keys schema/EventEnvelope)))

(def ^{:stratum 1} ExperimentPlanned
  "Accept additive payload fields while validating all defined envelope types."
  [:and (mu/open-schema (envelope/allow-optional-nil opsv/ExperimentPlanned))
   (envelope/allow-optional-nil schema/EventEnvelope)
   (mu/select-keys publication/EnvelopeDraft (conj planning-scope-fields :timestamp))])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} normalize-plan
  "Use N3 nil/absence equivalence for retained plan envelopes only."
  [record]
  (if (= :opsv.experiment/planned (:event/type record))
    (envelope/omit-optional-nils optional-planning-envelope-keys record)
    record))

(comment ExperimentPlanned)
