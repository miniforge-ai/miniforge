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
(ns ai.miniforge.job-contract.schemas
  "What `GET /v1/schemas/{name}` and `GET /v1` serve: each /v1 body's JSON
   Schema document by name, and the service descriptor listing the
   accepted body revisions and each document's digest."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.document :as document]
   [ai.miniforge.job-contract.history :as history]
   [ai.miniforge.job-contract.messages :as msg]
   [ai.miniforge.job-contract.record :as record]
   [ai.miniforge.job-contract.schema :as schema])
  (:import
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} bodies
  "Each /v1 body, by the name its document is served under."
  {"artifact"           record/ArtifactRef
   "artifacts"          record/Artifacts
   "control-request"    schema/ControlRequest
   "control-status"     record/ControlStatus
   "error-body"         record/ErrorBody
   "events-page"        history/EventsPage
   "job"                record/Job
   "job-ref"            record/JobRef
   "receipts"           record/Receipts
   "service-descriptor" record/ServiceDescriptor
   "submit-request"     schema/SubmitRequest
   "workflows"          record/Workflows})

(defn ^{:stratum 0} sha256-hex
  "Lowercase SHA-256 hex of `text`'s UTF-8 bytes, so a client can check a
   document it fetched against the digest the descriptor lists."
  [^String text]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text StandardCharsets/UTF_8))]
    (format "%064x" (BigInteger. 1 digest))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} documents
  "Each body's document as JSON text, by name, generated once."
  (update-vals bodies document/document))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} descriptor
  "The service descriptor, a `ServiceDescriptor` value."
  {:api-versions (vec (sort schema/api-versions))
   :schema-digests (update-vals documents sha256-hex)})

(defn ^{:stratum 2} schema-document
  "The document named `name`, as JSON text; else a :not-found anomaly."
  [name]
  (or (get documents name)
      (let [subtype :anomalies.job-contract/unknown-schema]
        (anomaly/sub-anomaly :not-found subtype (msg/t subtype) {:schema/name name}))))

(comment
  (keys documents)
  descriptor
  (schema-document "job-ref"))
