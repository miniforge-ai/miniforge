;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.run-record-config
  "Resolve deployer-owned record limits before using the retained store."
  (:require [ai.miniforge.config.interface :as config]
            [ai.miniforge.file-durability.interface :as durability]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/execution-grant/retained-run-record.edn")

(defn ^{:stratum 0} load-budget [resource-path]
  (m/coerce durability/RecordOperationBudget (config/load-config-resource resource-path)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} budget (load-budget resource))

(comment budget)
