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
(ns ai.miniforge.sandbox-lifecycle.interface.applied
  "API surface class 1. Verify applied resource limits for the initial orders lease."
  (:require
   [ai.miniforge.sandbox-lifecycle.applied :as applied]
   [ai.miniforge.sandbox-lifecycle.applied-schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} matches?
  "Supply the approved total and per-role budgets and a fresh independent
   inventory tied to the same placement and challenge. Join the live pod
   requests and limits to the runtime controls by exact container ID before
   calling. CPU and memory require runtime readings. Ephemeral storage here
   checks the assigned limit only. No isolation verdict or grant."
  [expected actual]
  (and (schema/valid? [expected actual])
       (applied/matches? expected actual)))
