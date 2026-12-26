;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.retained-scope-spec
  "Historical workflow position envelope for N3 §7.5 chain edges."
  (:require [ai.miniforge.event-stream.retained-envelope-spec :as retained]
            [ai.miniforge.event-stream.schema :as envelope]
            [ai.miniforge.event-stream.scope-catalog :as catalog]
            [ai.miniforge.schema.interface :as schema]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} HistoricalChainEdge
  [:and (retained/allow-optional-nil envelope/EventEnvelope)
   [:map
    [:event/type [:fn catalog/historical-edge-type?]]
    [:event/version [:and schema/SemanticVersion [:fn #(str/starts-with? % "1.")]]]
    [:event/sequence-number nat-int?]
    [:scope/type {:optional true} [:maybe [:= :workflow]]]]])

(comment HistoricalChainEdge)
