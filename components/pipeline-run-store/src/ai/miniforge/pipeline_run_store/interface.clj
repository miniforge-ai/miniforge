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
(ns ai.miniforge.pipeline-run-store.interface
  "API surface class 1 (internal EDN). What a pipeline run leaves behind so
   that it can go on after its process died."
  (:require
   [ai.miniforge.pipeline-run-store.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} RunState
  "The schema of a run's state."
  schema/RunState)

(comment
  RunState)
