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
(ns ai.miniforge.sandbox-lifecycle.interface.discovery
  "API surface class 2. First-party local capability negotiation."
  (:require [ai.miniforge.sandbox-lifecycle.discovery :as discovery]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} negotiate
  "Given trusted :target, :tenant and :operator ID pins, a command keyword,
   required isolation keyword (nil if unconstrained), byte limit and authenticated
   GET /v1/capabilities bytes, return the checked offer or nil. Use :capabilities
   for discovery alone. Support grants no authority and proves no provider state."
  [pins command profile limit data]
  (when (and (map? pins) (not (sorted? pins)) (not (record? pins))
             (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
    (discovery/select-offer pins command profile data)))

(comment (negotiate {} :capabilities nil 1024 (byte-array 0)))
