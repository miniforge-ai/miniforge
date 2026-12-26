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
(ns ai.miniforge.sandbox-admission.interface.approval
  "API surface class 1. Internal EDN check for independent control."
  (:require
   [ai.miniforge.sandbox-admission.independence :as review]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} independent?
  "Check a verified approval against the current tenant snapshot. Supply
   authenticated actors with canonical controller IDs and the recomputed
   transaction digest under the commit fence. True only rules out a conflict.
   The caller must still authorize the reviewer and the effect."
  [snapshot basis worker reviewer approval now]
  (review/independent? snapshot basis worker reviewer approval now))
