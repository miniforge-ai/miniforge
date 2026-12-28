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
(ns ai.miniforge.connector.protocol)

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} Connector
  "Base connector protocol. All connectors must implement connect and close."
  (connect [this config auth]
    "Establish connection. Returns {:connection/handle str :connector/status keyword}
     or a canonical anomaly map when connection input is invalid.")
  (close [this handle]
    "Terminate connection. Returns {:connector/status :closed}"))

(defprotocol ^{:stratum 0} SourceConnector
  "Source connector protocol for data extraction."
  (discover [this handle opts]
    "Discover available schemas. Returns {:schemas [...] :discover/total-count long}
     or a canonical anomaly map for unavailable, invalid, or unknown-handle input.")
  (extract [this handle schema-name opts]
    "Extract records. Returns {:records [...] :extract/cursor map :extract/has-more bool}
     or a canonical anomaly map for unavailable, invalid, or unknown-handle input.")
  (checkpoint [this handle connector-id cursor-state]
    "Persist cursor state. Returns {:checkpoint/id uuid :checkpoint/status :committed}"))

(defprotocol ^{:stratum 0} SinkConnector
  "Sink connector protocol for data publication."
  (publish [this handle schema-name records opts]
    "Write records. `opts` holds :publish/record-ids, one distinct string per
     record, in the records' order. Returns {:publish/receipts [receipt ...]}
     with exactly one receipt per record id (see
     ai.miniforge.connector.receipt/Receipt), or a canonical anomaly map."))

(defprotocol ^{:stratum 0} WholeOutputSink
  "What a sink implements when its every publish writes an output complete in
   itself, whatever the publish mode."
  (whole-output? [this]
    "True. A run that goes on from an earlier one then gives the sink all its
     records again: an output of only the open ones would lose the rest."))
