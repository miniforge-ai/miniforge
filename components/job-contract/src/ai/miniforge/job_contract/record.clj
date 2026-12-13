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
(ns ai.miniforge.job-contract.record
  "Response records of the /v1 job API. Each is closed, so the service
   never sends a field the contract does not declare; a client ignores
   fields it does not know. A job's state fields move independently:
   execution finishing says nothing about whether its result is accepted."
  (:require
   [ai.miniforge.caller-identity.interface :as caller-identity]
   [ai.miniforge.job-contract.schema :as schema]
   [ai.miniforge.job-contract.spelling :as spelling]
   [clojure.string :as str])
  (:import [java.util Locale]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Timestamp
  "A `java.time.Instant`; an ISO-8601 UTC string on the wire."
  [:fn {:decode/json spelling/->instant :encode/json str :json-schema {:type "string" :format "date-time"}}
   spelling/instant?])

(def ^{:stratum 0} execution-states [:admitted :running :completed :failed :cancelled])

(def ^{:stratum 0} environment-states [:none :acquiring :ready :releasing :released :uncertain])

(def ^{:stratum 0} domain-states
  "Only the service's trusted check validates a candidate and only an
   acceptance decision accepts one; worker output never moves this state."
  [:none :candidate :validated :accepted :published :rejected])

(def ^{:stratum 0} delivery-states [:none :pending :delivered :failed])

(def ^{:stratum 0} control-states
  "Queued: the control is stored. Applied: it took effect. Verified: the
   effect was observed afterwards. Refused: it had no effect."
  [:queued :applied :verified :refused])

(def ^{:stratum 0} effect-outcomes [:applied :failed :uncertain])

(def ^{:stratum 0} ^:private media-type-pattern
  #"\A[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*\z")

(def ^{:stratum 0} error-codes
  "What a client branches on in an error body. Closed, like every enum here.
   `internal` is a fault on the service's side. `timeout` is a request the
   service did not answer in time; its work may still finish."
  [:invalid-request :unsupported :not-authenticated :forbidden :not-found :key-conflict
   :stale :gone :not-write-ready :cursor-diverged :cursor-ahead :cursor-expired :internal :timeout])

(defn- ^{:stratum 0} state-of
  "A closed map holding a `:state` from `states`, then `entries`."
  [states & entries]
  (into [:map {:closed true} [:state (apply schema/enum states)]] entries))

(def ^{:stratum 0} ServiceDescriptor
  "Body of `GET /v1`."
  [:map {:closed true}
   [:api-versions [:vector schema/ApiVersion]]
   [:schema-digests [:map-of schema/Name schema/Sha256Hex]]])

(def ^{:stratum 0} JobRef
  "Body of a submit replay whose run the caller may no longer read: the
   run's id and nothing else."
  [:map {:closed true}
   [:run-id :uuid]])

(def ^{:stratum 0} WorkflowDescriptor
  "One entry of `GET /v1/workflows`: a published workflow the caller may
   run. `input-schema` is the JSON Schema its `inputs` must meet."
  [:map {:closed true}
   [:id schema/Name]
   [:version schema/WorkflowVersion]
   [:description {:optional true} schema/Text]
   [:input-schema schema/JsonObject]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} media-type-essence
  "Project a MIME value to its type and subtype, or nil for an invalid essence."
  [value]
  (when (and (string? value) (not (re-find #"[\r\n]" value)))
    (let [^String raw (str/trim (first (str/split value #";" 2)))
          essence (.toLowerCase raw Locale/ROOT)]
      (when (and (<= (count essence) 128) (re-matches media-type-pattern essence))
        essence))))

(def ^{:stratum 1} ArtifactRef
  "An artifact attached to the requested run. The artifact ID addresses
   its content under the run's artifacts path. The media type is its
   lowercase MIME essence without parameters."
  [:map {:closed true}
   [:artifact-id :uuid]
   [:sha256 schema/Sha256Hex]
   [:size-bytes schema/Revision]
   [:media-type [:and [:string {:max 128}] [:re media-type-pattern]]]])

(def ^{:stratum 1} ReceiptRef
  "A reference to a recorded receipt for the requested run. Its digest
   identifies the authority's immutable receipt representation."
  [:map {:closed true}
   [:receipt-id :uuid]
   [:kind schema/Name]
   [:recorded-at Timestamp]
   [:sha256 schema/Sha256Hex]])

(def ^{:stratum 1} Workflows
  "Body of `GET /v1/workflows`. An object rather than a bare array, so a
   later minor revision can add fields beside the list."
  [:map {:closed true}
   [:workflows [:vector WorkflowDescriptor]]])

(def ^{:stratum 1} run-states
  "Each state dimension of a run and the values it takes. The run model
   (`job-run`) defines its machines over exactly these values."
  {:execution   execution-states
   :environment environment-states
   :domain      domain-states
   :delivery    delivery-states
   :control     control-states})

(def ^{:stratum 1} PendingApproval
  "An approval gate waiting for a decision bound to this policy revision
   and, when the gate guards a candidate, to that candidate."
  [:map {:closed true}
   [:approval-id :uuid]
   [:gate schema/Name]
   [:candidate-hash {:optional true} schema/Sha256Hex]
   [:policy-revision caller-identity/PolicyRevision]
   [:expires-at Timestamp]])

(def ^{:stratum 1} Timeline
  "When an effect was requested, applied and verified, each kept apart:
   an applied effect is never reported as verified."
  [:map {:closed true}
   [:requested-at {:optional true} Timestamp]
   [:applied-at {:optional true} Timestamp]
   [:verified-at {:optional true} Timestamp]
   [:outcome {:optional true} (apply schema/enum effect-outcomes)]])

(def ^{:stratum 1} ControlStatus
  [:map {:closed true}
   [:control-id :uuid]
   [:kind schema/ControlKind]
   [:state (apply schema/enum control-states)]
   [:requested-at Timestamp]
   [:applied-at {:optional true} Timestamp]
   [:verified-at {:optional true} Timestamp]])

(def ^{:stratum 1} ErrorBody
  "Body of every error response: a code to branch on and a message for people."
  [:map {:closed true}
   [:error (apply schema/enum error-codes)]
   [:message schema/Text]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Artifacts
  [:map {:closed true}
   [:artifacts [:vector ArtifactRef]]])

(def ^{:stratum 2} Receipts
  [:map {:closed true}
   [:receipts [:vector ReceiptRef]]])

(def ^{:stratum 2} Job
  "Body of `GET /v1/jobs/{run_id}`."
  [:map {:closed true}
   [:run-id :uuid]
   [:workflow schema/WorkflowRef]
   [:created-at Timestamp]
   [:revision schema/Revision]
   [:history-hash schema/Sha256Hex]
   [:policy-revision caller-identity/PolicyRevision]
   [:execution (state-of execution-states [:attempt [:int {:min 0}]])]
   [:environment (state-of environment-states)]
   [:domain (state-of domain-states [:candidate-hash {:optional true} schema/Sha256Hex])]
   [:delivery (state-of delivery-states)]
   [:cancellation Timeline]
   [:cleanup Timeline]
   [:pending-approvals [:vector PendingApproval]]
   [:controls [:vector ControlStatus]]])

(comment
  run-states
  (state-of delivery-states))
