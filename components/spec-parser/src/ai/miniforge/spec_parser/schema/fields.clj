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
(ns ai.miniforge.spec-parser.schema.fields
  "Malli schemas of the values a workflow spec's fields hold, from which
   `ai.miniforge.spec-parser.schema` builds the whole spec's.")

;------------------------------------------------------------------------------ Layer 0

;; Enums and base types
(def ^{:stratum 0} intent-types
  [:refactor :feature :bugfix :general :chore :docs :test :performance])

(def ^{:stratum 0} source-formats
  [:yaml :edn :json :markdown])

(def ^{:stratum 0} PlanTask
  [:map
   [:task/id [:or :keyword :uuid]]
   [:task/description :string]
   [:task/type {:optional true} :keyword]
   [:task/dependencies {:optional true} [:vector [:or :keyword :uuid]]]])

(def ^{:stratum 0} CodeArtifact
  [:map
   [:code/id [:or :string :uuid]]
   [:code/files {:optional true} [:vector :string]]])

(def ^{:stratum 0} time-limits
  "Map entries for the time limits a spec may set on a gate's or a phase's
   command, in milliseconds. A capsule takes 0 as no limit at all, so a
   command that hangs there would never be stopped."
  [[:spec/test-timeout-ms {:optional true} pos-int?]
   [:test-timeout-ms {:optional true} pos-int?]
   [:spec/load-timeout-ms {:optional true} pos-int?]])

;------------------------------------------------------------------------------ Layer 1

;; Composite schemas
(def ^{:stratum 1} SpecIntent
  [:map
   [:type (into [:enum] intent-types)]
   [:scope {:optional true} [:vector :string]]])

(def ^{:stratum 1} SpecProvenance
  [:map
   [:source-file :string]
   [:source-format (into [:enum] source-formats)]
   [:loaded-at inst?]
   [:file-size :int]])
