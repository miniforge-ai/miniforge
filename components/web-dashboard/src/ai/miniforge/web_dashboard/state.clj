;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.web-dashboard.state
  "State management for web dashboard — thin re-export from sub-namespaces."
  (:require
   [ai.miniforge.web-dashboard.state.core :as core]
   [ai.miniforge.web-dashboard.state.trains :as trains]
   [ai.miniforge.web-dashboard.state.workflows :as workflows]
   [ai.miniforge.web-dashboard.state.fleet :as fleet]
   [ai.miniforge.web-dashboard.state.archive :as archive]))

;------------------------------------------------------------------------------ Layer 0

;; Re-exports from sub-namespaces
;; core
(def ^{:stratum 0} create-state core/create-state)

(def ^{:stratum 0} get-uptime core/get-uptime)

;; trains
(def ^{:stratum 0} get-trains trains/get-trains)

(def ^{:stratum 0} get-train-detail trains/get-train-detail)

(def ^{:stratum 0} train-action! trains/train-action!)

(def ^{:stratum 0} get-dags trains/get-dags)

(def ^{:stratum 0} get-dag-state trains/get-dag-state)

(def ^{:stratum 0} get-configured-repos trains/get-configured-repos)

(def ^{:stratum 0} add-configured-repo! trains/add-configured-repo!)

(def ^{:stratum 0} discover-configured-repos! trains/discover-configured-repos!)

(def ^{:stratum 0} sync-configured-repos! trains/sync-configured-repos!)

;; workflows
(def ^{:stratum 0} get-workflows workflows/get-workflows)

(def ^{:stratum 0} get-workflow-detail workflows/get-workflow-detail)

(def ^{:stratum 0} get-events workflows/get-events)

;; archive
(def ^{:stratum 0} archive-loading? archive/archive-loading?)

(def ^{:stratum 0} get-archived-workflows archive/get-archived-workflows)

(def ^{:stratum 0} get-archived-workflow-events archive/get-archived-workflow-events)

(def ^{:stratum 0} delete-archived-workflow! archive/delete-archived-workflow!)

(def ^{:stratum 0} apply-retention! archive/apply-retention!)

;; fleet
(def ^{:stratum 0} calculate-risk-score fleet/calculate-risk-score)

(def ^{:stratum 0} compute-stats fleet/compute-stats)

(def ^{:stratum 0} compute-risk-analysis fleet/compute-risk-analysis)

(def ^{:stratum 0} get-fleet-state fleet/get-fleet-state)

(def ^{:stratum 0} get-risk-analysis fleet/get-risk-analysis)

(def ^{:stratum 0} get-recent-activity fleet/get-recent-activity)

(def ^{:stratum 0} get-evidence-state fleet/get-evidence-state)

;------------------------------------------------------------------------------ Layer 1

;; Composite state
(defn ^{:stratum 1} get-dashboard-state
  "Get complete dashboard state for initial load.
   Computes shared data once to avoid redundant calls.
   Combines live and archived workflows for stats and summaries."
  [state]
  (let [fleet-data (get-fleet-state state)
        trains (:trains fleet-data)
        live-wfs (get-workflows state)
        archived-wfs (get-archived-workflows state)
        all-wfs (concat live-wfs archived-wfs)]
    {:stats (compute-stats trains all-wfs)
     :fleet fleet-data
     :risk (get-risk-analysis state)
     :activity (get-recent-activity state)
     :workflows (take 10 (if (seq live-wfs) live-wfs archived-wfs))}))
