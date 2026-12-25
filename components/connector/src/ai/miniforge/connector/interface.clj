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
(ns ai.miniforge.connector.interface
  (:require [ai.miniforge.connector.core :as core]
            [ai.miniforge.connector.cursor :as cursor]
            [ai.miniforge.connector.handles :as handles]
            [ai.miniforge.connector.protocol :as protocol]
            [ai.miniforge.connector.receipt :as receipt]
            [ai.miniforge.connector.result :as result]
            [ai.miniforge.connector.retry :as retry]
            [ai.miniforge.connector.state :as state]
            [ai.miniforge.connector.validation :as validation]))

;------------------------------------------------------------------------------ Layer 0

;; -- Handle registry (per-connector instance state) --
(def ^{:stratum 0} create-handle-registry
  "Create a new, empty handle registry. Returns an atom wrapping an empty map,
   used by a connector to hold its per-instance handle->state entries."
  handles/create)

(def ^{:stratum 0} get-handle
  "Look up handle state by handle id in `store`. Returns the stored state value,
   or nil when the handle is not present."
  handles/get-handle)

(def ^{:stratum 0} store-handle!
  "Associate handle id with `state` in `store`. Mutates the registry atom and
   returns the new registry map."
  handles/store-handle!)

(def ^{:stratum 0} remove-handle!
  "Remove `handle` and its state from `store`. Mutates the registry atom and
   returns the new registry map (without the handle)."
  handles/remove-handle!)

(def ^{:stratum 0} touch-handle!
  "Set `:last-request-at` for `handle` to the current epoch-millis. Mutates the
   registry atom and returns the new registry map."
  handles/touch-handle!)

;; -- Connector Protocol --
(def ^{:stratum 0} Connector
  "Base connector protocol. Implementations must provide connect and close."
  protocol/Connector)

(def ^{:stratum 0} SourceConnector
  "Source connector protocol for data extraction. Provides discover, extract,
   and checkpoint."
  protocol/SourceConnector)

(def ^{:stratum 0} SinkConnector
  "Sink connector protocol for data publication. Provides publish."
  protocol/SinkConnector)

(def ^{:stratum 0} WholeOutputSink
  "Protocol for a sink whose every publish writes an output complete in
   itself. Provides whole-output?."
  protocol/WholeOutputSink)

;; -- Protocol Method Delegates --
(defn ^{:stratum 0} connect
  "Establish connection to external system."
  [connector config auth]
  (protocol/connect connector config auth))

(defn ^{:stratum 0} close
  "Terminate connection and release resources."
  [connector handle]
  (protocol/close connector handle))

(defn ^{:stratum 0} discover
  "Discover available schemas from source connector."
  [connector handle opts]
  (protocol/discover connector handle opts))

(defn ^{:stratum 0} extract
  "Extract records from source connector."
  [connector handle schema-name opts]
  (protocol/extract connector handle schema-name opts))

(defn ^{:stratum 0} checkpoint
  "Persist cursor state for source connector."
  [connector handle connector-id cursor-state]
  (protocol/checkpoint connector handle connector-id cursor-state))

(defn ^{:stratum 0} whole-output?
  "Whether `connector` says that its every publish writes an output complete
   in itself."
  [connector]
  (and (satisfies? protocol/WholeOutputSink connector)
       (true? (protocol/whole-output? connector))))

(defn ^{:stratum 0} publish
  "Write records to sink connector. `opts` must hold :publish/record-ids, one
   distinct string per record; the sink returns one receipt per id."
  [connector handle schema-name records opts]
  (protocol/publish connector handle schema-name records opts))

;; -- Connector Types --
(def ^{:stratum 0} connector-types
  "Set of valid connector type keywords (N2 §1): #{:source :sink :bidirectional}."
  core/connector-types)

(def ^{:stratum 0} connector-capabilities
  "Set of valid connector capability keywords (N2 §1.4), e.g. :cap/discovery,
   :cap/incremental, :cap/batch, :cap/upsert, :cap/transactions,
   :cap/rate-limiting, :cap/pagination."
  core/connector-capabilities)

;; -- Retry Policy Presets --
(def ^{:stratum 0} retry-policies
  "Map of preset-key → retry-policy-map (loaded from EDN)."
  retry/retry-policies)

(defn ^{:stratum 0} retry-policy
  "Return the retry policy preset for `policy-key` (e.g. `:default`, `:none`).
   Throws when the key is unknown."
  [policy-key]
  (retry/retry-policy policy-key))

;; -- Registration --
(defn ^{:stratum 0} create-connector
  "Create a connector registration map.
   Required: :connector/name, :connector/type, :connector/version,
             :connector/capabilities, :connector/auth-methods,
             :connector/retry-policy, :connector/maintainer
   Returns {:success? true :connector ...} or {:success? false :errors [...]}"
  [opts]
  (core/create-connector opts))

(defn ^{:stratum 0} validate-connector
  "Validate a connector registration against N2 §7.1."
  [connector]
  (core/validate-connector connector))

;; -- Connector State --
(defn ^{:stratum 0} create-connector-state
  "Create initial ConnectorState for a connector instance."
  [connector-id]
  (state/create-connector-state connector-id))

(defn ^{:stratum 0} update-state
  "Update connector state. Returns new state."
  [state updates]
  (state/update-state state updates))

(defn ^{:stratum 0} record-batch
  "Record a batch of processed records in state."
  [state records-processed records-failed]
  (state/record-batch state records-processed records-failed))

;; -- Cursor --
(def ^{:stratum 0} cursor-types
  "Set of valid cursor type keywords (N2 §2.2.1):
   #{:timestamp-watermark :offset :sequence-id :version-id}."
  cursor/cursor-types)

(defn ^{:stratum 0} create-cursor
  "Create a cursor of the given type with initial value."
  [cursor-type initial-value]
  (cursor/create-cursor cursor-type initial-value))

(defn ^{:stratum 0} advance-cursor
  "Advance cursor to new position. Returns updated cursor."
  [cursor new-value]
  (cursor/advance-cursor cursor new-value))

(defn ^{:stratum 0} validate-cursor
  "Validate cursor structure."
  [cursor]
  (cursor/validate-cursor cursor))

;; -- Result Factories --
(def ^{:stratum 0} connect-result
  "Build the Connector/connect result map from `handle`. Returns
   {:connection/handle handle, :connector/status :connected,
    :connection/opened-at Instant}."
  result/connect-result)

(def ^{:stratum 0} close-result
  "Build the Connector/close result map. Takes no args. Returns
   {:connector/status :closed, :connection/closed-at Instant}."
  result/close-result)

(def ^{:stratum 0} discover-result
  "Build the SourceConnector/discover result map from `schemas` (a seq).
   Returns {:schemas schemas, :discover/total-count (count schemas)}."
  result/discover-result)

(def ^{:stratum 0} extract-result
  "Build the SourceConnector/extract result map from `records`, `cursor`, and
   `has-more`. Returns {:records records, :extract/cursor cursor,
   :extract/has-more has-more, :extract/row-count (count records),
   :extract/completed-at Instant}."
  result/extract-result)

(def ^{:stratum 0} checkpoint-result
  "Build the SourceConnector/checkpoint result map from `cursor-state`. Returns
   {:checkpoint/id UUID, :checkpoint/created Instant,
    :checkpoint/status :committed, :checkpoint/cursor cursor-state}."
  result/checkpoint-result)

;; -- Publish Receipts --
(def ^{:stratum 0} receipt
  "One record's receipt, from a record id, a status (:acknowledged, :failed or
   :unknown) and, when something went wrong, an error message."
  receipt/receipt)

(def ^{:stratum 0} publish-result
  "The SinkConnector/publish result holding `receipts`, one per record."
  receipt/publish-result)

(def ^{:stratum 0} acknowledge-all
  "The publish result of a sink that wrote every record or none, from the
   record ids."
  receipt/acknowledge-all)

(def ^{:stratum 0} check-receipts
  "From the record ids a sink was given and its publish result, the receipts
   as {record-id receipt} when there is exactly one for each; otherwise an
   :invalid-input anomaly whose :receipt/problems name each malformed,
   duplicate, contradictory, unrequested or missing receipt."
  receipt/check-receipts)

;; -- Shared Validation Helpers --
;;
;; Anomaly-returning variants (preferred):
(def ^{:stratum 0} require-handle
  "Look up handle state in `store` by `handle`. Returns the stored state on
   success; returns a `:not-found` anomaly map when the handle is unknown.
   Optional 3rd arg `{:message string, :connector keyword}` customizes the
   anomaly message and adds the connector to `:anomaly/data`."
  validation/require-handle)

(def ^{:stratum 0} validate-auth
  "Validate credential reference `auth`. Returns nil when `auth` is nil or
   validation succeeds; returns an `:invalid-input` anomaly map when validation
   fails. Optional 2nd arg `{:message string, :connector keyword}` customizes
   the anomaly message and adds the connector to `:anomaly/data`."
  validation/validate-auth)
