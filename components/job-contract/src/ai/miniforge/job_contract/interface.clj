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
(ns ai.miniforge.job-contract.interface
  "Public API of the job-contract component: the versioned values of the
   /v1 job API, an API surface of class 3, customer extension (see
   docs/architecture/job-service-api.md). A job is a run of a published
   miniforge workflow. Values are EDN with kebab-case keys, projected to
   flat JSON with snake_case keys.

   Request bodies are closed. A field naming a tenant, role, scope, grant,
   entitlement, approval or acceptance is an unknown field, so the body is
   refused before anything acts on it. Identity and authorization belong to
   ports outside this contract; it holds only the `actions` they decide on."
  (:require
   [ai.miniforge.job-contract.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

;; Values
(def ^{:stratum 0} api-versions schema/api-versions)

(def ^{:stratum 0} SubmitRequest schema/SubmitRequest)

(def ^{:stratum 0} ControlRequest schema/ControlRequest)

;; Actions
(def ^{:stratum 0} actions schema/actions)

(defn ^{:stratum 0} control-action
  "The action in `actions` a control of `kind` takes: `:run/control` for a
   cancel or an input, `:run/approve` and `:run/accept` for the decisions."
  [kind]
  (schema/control-action kind))
