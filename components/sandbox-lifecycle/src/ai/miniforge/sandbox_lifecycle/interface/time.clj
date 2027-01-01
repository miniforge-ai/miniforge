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
(ns ai.miniforge.sandbox-lifecycle.interface.time
  "API surface class 1. Display arithmetic for N3 Sandbox timestamps."
  (:require
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} seconds
  "Return exact decimal seconds since 1970 including N3 leap insertions,
   or nil outside the UTC profile. For differences between display times
   only. Keep the original strings in records and on the wire."
  [value]
  (timestamp/seconds value))

(comment (seconds "2016-12-31T23:59:60.5Z"))
