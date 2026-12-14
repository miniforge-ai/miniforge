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
   the `caller-identity` ports, which own the run actions; `control-action`
   names the one each control kind takes."
  (:require
   [ai.miniforge.job-contract.digest :as digest]
   [ai.miniforge.job-contract.history :as history]
   [ai.miniforge.job-contract.record :as record]
   [ai.miniforge.job-contract.schema :as schema]
   [ai.miniforge.job-contract.schemas :as schemas]
   [ai.miniforge.job-contract.wire :as wire]))

;------------------------------------------------------------------------------ Layer 0

;; Values
(def ^{:stratum 0} api-versions schema/api-versions)

(def ^{:stratum 0} SubmitRequest schema/SubmitRequest)

(def ^{:stratum 0} ControlRequest schema/ControlRequest)

(def ^{:stratum 0} Job record/Job)

(def ^{:stratum 0} WorkflowDescriptor record/WorkflowDescriptor)

(def ^{:stratum 0} ServiceDescriptor record/ServiceDescriptor)

(def ^{:stratum 0} ErrorBody record/ErrorBody)

(def ^{:stratum 0} Workflows record/Workflows)

(def ^{:stratum 0} ArtifactRef record/ArtifactRef)

(def ^{:stratum 0} ControlStatus record/ControlStatus)

(def ^{:stratum 0} media-type-essence
  "Normalize source metadata to ArtifactRef's lowercase MIME essence."
  record/media-type-essence)

(def ^{:stratum 0} Artifacts record/Artifacts)

(def ^{:stratum 0} Receipts record/Receipts)

(def ^{:stratum 0} JobRef record/JobRef)

(def ^{:stratum 0} Event history/Event)

(def ^{:stratum 0} EventsPage history/EventsPage)

(def ^{:stratum 0} Cursor schema/Cursor)

;; Run values the run model builds on
(def ^{:stratum 0} run-states
  "Each state dimension of a job's run, keyed by name, and its values."
  record/run-states)

(def ^{:stratum 0} WorkflowRef schema/WorkflowRef)

(def ^{:stratum 0} Timestamp record/Timestamp)

(def ^{:stratum 0} Sha256Hex schema/Sha256Hex)

(def ^{:stratum 0} ControlKind schema/ControlKind)

(def ^{:stratum 0} Decision schema/Decision)

;; Actions
(defn ^{:stratum 0} control-action
  "The run action, one of the `caller-identity` actions, a control of `kind`
   takes: `:run/control` for a cancel or an input, `:run/approve` and
   `:run/accept` for the decisions."
  [kind]
  (schema/control-action kind))

(defn ^{:stratum 0} decision-kind?
  "True when a control of `kind` carries a decision: the approval and
   acceptance decisions."
  [kind]
  (schema/decision-kind? kind))

;; JSON bodies
(defn ^{:stratum 0} read-submit
  "The SubmitRequest JSON `text` holds. Otherwise an anomaly:
   :unsupported when `api_version` names a revision this service does not
   accept, checked first; :invalid-input when the text is not one JSON
   object of the request's shape, an unknown field included."
  [text]
  (wire/read-versioned schema/SubmitRequest schema/api-versions text))

(defn ^{:stratum 0} read-control
  "The ControlRequest JSON `text` holds. Otherwise an anomaly, decided as
   for `read-submit`: :unsupported for an `api_version` this service does
   not accept, checked first; :invalid-input for anything else."
  [text]
  (wire/read-versioned schema/ControlRequest schema/api-versions text))

(defn ^{:stratum 0} read-value
  "The `value-schema` value JSON `text` holds, or an :invalid-input anomaly."
  [value-schema text]
  (wire/read-value value-schema text))

(defn ^{:stratum 0} write-value
  "`value` as JSON text, or a :fault anomaly when it is not a
   `value-schema` value."
  [value-schema value]
  (wire/write-value value-schema value))

;; Cursors
(defn ^{:stratum 0} cursor
  "The `Cursor` of a reader that has read `position` events of a run,
   after which the run's history hash is `history-hash`."
  [position history-hash]
  (history/cursor position history-hash))

(defn ^{:stratum 0} read-cursor
  "`{:position p :history-hash h}` from the `Cursor` `text`, a query
   parameter a client sent back; else an :invalid-input anomaly."
  [text]
  (history/read-cursor text))

;; Schema documents
(def ^{:stratum 0} service-descriptor
  "The `ServiceDescriptor` `GET /v1` answers: the body revisions this
   service accepts, and the SHA-256 of each schema document's text."
  schemas/descriptor)

(defn ^{:stratum 0} schema-document
  "The JSON Schema document of the /v1 body named `name`, as the JSON text
   `GET /v1/schemas/{name}` answers; else a :not-found anomaly. A document
   leaves open what its schema checks with a function, such as which
   payload fields a control kind takes; the service checks those."
  [name]
  (schemas/schema-document name))

;; Request hashes
(defn ^{:stratum 0} request-hash
  "SHA-256 hex identifying `request`, a value `read-submit` (`kind`
   :submit) or `read-control` (`kind` :control) returned. Equal values
   hash equal however their JSON was spelled."
  [kind request]
  (digest/request-hash kind request))
