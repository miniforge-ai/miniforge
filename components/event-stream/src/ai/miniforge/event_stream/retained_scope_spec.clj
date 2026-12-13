;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.retained-scope-spec
  "Historical workflow position envelope for N3 §7.5 chain edges."
  (:require [ai.miniforge.event-stream.schema :as envelope]
            [ai.miniforge.event-stream.scope-catalog :as catalog]
            [ai.miniforge.schema.interface :as schema]
            [clojure.string :as str]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} optional-or-nil [[key properties child]]
  (let [value-schema (if (:optional properties) [:maybe child] child)]
    (conj (cond-> [key] (seq properties) (conj properties)) value-schema)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} RetainedEnvelope
  "N3 §2.1.1 treats nil and absence alike only for optional fields."
  (into [:map] (map optional-or-nil) (m/children envelope/EventEnvelope)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} HistoricalChainEdge
  [:and RetainedEnvelope
   [:map
    [:event/type [:fn catalog/historical-edge-type?]]
    [:event/version [:and schema/SemanticVersion [:fn #(str/starts-with? % "1.")]]]
    [:event/sequence-number nat-int?]
    [:scope/type {:optional true} [:maybe [:= :workflow]]]]])

(comment HistoricalChainEdge)
