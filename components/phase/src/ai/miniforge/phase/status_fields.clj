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
(ns ai.miniforge.phase.status-fields
  "Read the status fields of a phase result map: the outer status under one
   of `status-keys`, and the agent's status under [:result :status].")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} status-keys
  "Keys to try when extracting status from a map, in priority order."
  [:status :execution/status :step/status :chain/status])

(def ^{:stratum 0} ^:private inner-failure-statuses
  #{:error :failed :failure})

(defn- ^{:stratum 0} result-status
  [m]
  (get-in m [:result :status]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} outer-status
  "The first truthy value in `m` under `status-keys`, tried in order, or nil."
  [m]
  (when m (some m status-keys)))

(defn- ^{:stratum 1} failure-status
  [m]
  (let [status (result-status m)]
    (when (contains? inner-failure-statuses status)
      :failed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} completed-with-inner-failure?
  ":failed when the outer status is :completed and the agent's status is
   :error, :failed or :failure; otherwise falsey."
  [m]
  (and (= :completed (outer-status m))
       (failure-status m)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (outer-status {:execution/status :running})
  ;; => :running

  (completed-with-inner-failure? {:status :completed :result {:status :error}})
  ;; => :failed

  :leave-this-here)
