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
(ns ai.miniforge.sandbox-lifecycle.interface.inspection
  "API surface class 1. Trusted standalone EDN ports for N5 inspection."
  (:require
   [ai.miniforge.sandbox-lifecycle.fence :as fence]
   [ai.miniforge.sandbox-lifecycle.inspection :as inspection]
   [ai.miniforge.sandbox-lifecycle.inspection-schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} inspect
  "After authentication and version negotiation, hold a consistent read
   through delivery. Supply the current actor and protected row. The service
   confirms the holder and active controller lease on the checked object.
   Never cache the returned projection."
  [id actor row]
  (if-let [checked (schema/checked-row id actor row)]
    (inspection/inspect id actor checked)
    :not-found))

(defn ^{:stratum 0} check-fence
  "After authorized replay lookup, check a new decode-mutation result
   against current authority. Hold the commit fence. A match still needs
   any destination, policy, delegation, budget and provider checks."
  [id actor row request]
  (if-let [action (schema/resolve-action id request)]
    (if-let [checked (schema/checked-row id actor row)]
      (fence/check-fence action actor checked request)
      :not-found)
    :invalid))
