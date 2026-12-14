;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.interface.retained-scope
  "N3 scope of a retained record for workflow position accounting, not publication."
  (:require [ai.miniforge.event-stream.retained-scope-spec :as spec]
            [ai.miniforge.event-stream.scope-catalog :as catalog]
            [ai.miniforge.event-stream.scope-policy :as current]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} historical-edge? (m/validator spec/HistoricalChainEdge))

(defn- ^{:stratum 0} current-workflow-id [event]
  (let [scope (current/scope event)]
    (when (and (vector? scope) (= :workflow (first scope)) (uuid? (second scope)))
      (second scope))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} workflow-id
  "Return the original Workflow identity, or nil for other or unsupported scopes.
   Preserve the retained v1 edge profile; do not rescope to the current chain
   counter. This is not payload validation, migration, or journal authenticity."
  [{:event/keys [type] :as event}]
  (when (keyword? type)
    (if (catalog/historical-edge-type? type)
      (when (historical-edge? event) (:workflow/id event))
      (current-workflow-id event))))

(comment (workflow-id {}))
