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
(ns ai.miniforge.sandbox-lifecycle.interface.verification
  "API surface class 1. Journal the initial local orders verification.
   Check the API surface class 2 JSON replies for that operation."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-lifecycle.action-confirmation :as action]
   [ai.miniforge.sandbox-lifecycle.confirmation :as confirmation]
   [ai.miniforge.sandbox-lifecycle.polling :as polling]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.verification :as verification])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/system.edn" :sandbox-lifecycle/messages))

(def ^{:stratum 0} create-length
  "The final event position for the initial local create. Bound its replay to this many advancing pages."
  confirmation/create-length)

(defn ^{:stratum 0} confirmed?
  "Supply a bounded authenticated snapshot and history from the same authorized
   local session. Pass one page of bytes or a vector of {:cursor request-token
   :body response-bytes} starting with nil. Apply the limit to each response.
   Confirm only the initial completed create.
   This result grants no access and says nothing about current health."
  [tenant operation limit snapshot-data page-data]
  (let [snapshot (polling/decode limit snapshot-data)]
    (boolean
     (and (uuid? tenant) (uuid? operation) snapshot (polling/snapshot? operation snapshot)
          (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}]
            (when-let [history (confirmation/history scope limit page-data)]
              (confirmation/confirmed? scope snapshot history)))))))

(def ^{:stratum 0} action-length action/action-length)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} action-result
  "Check the complete local reset or clone observation sequence. Require
   authenticated responses and a separately trusted receipt for this
   tenant and operation. Never construct the receipt from replay data.
   Supply the request and proof UUIDs, original attempt, intent digest,
   action, :mapping-revision, relation :revision, source, target and
   final verdict. Return :verified for agreement, :unproven for a complete
   replay without matching proof, or nil for an invalid replay. Confer no access."
  [tenant operation limit snapshot-data page-data receipt]
  (let [snapshot (polling/decode limit snapshot-data)]
    (when (and (uuid? tenant) (= (str tenant) (get-in receipt [:pins :tenant]))
               (uuid? operation) snapshot (polling/snapshot? operation snapshot))
      (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}]
        (when-let [history (confirmation/history scope limit page-data action-length)]
          (action/result snapshot history receipt))))))

(defn ^{:stratum 1} record!
  "Hold the service fence and supply the original create facts and confirmed
   acquisition. After seeding call :begin with nil. Use :observe then :finish
   with the same protected verifier and evidence UUIDs and aggregate status.
   Validate target, generation, policy, deadline, live placement and independent
   data evidence outside this journal before reporting a pass. Grant no access."
  [ports facts attempt receipt step proof now]
  (if (and (instance? Instant now) (uuid? attempt) (start/valid? facts)
           (settlement/valid? receipt) (= :acquired (:outcome receipt))
           (= (:operation facts) (:operation-id receipt))
           (verification/valid? step proof))
    (verification/record! ports facts attempt receipt step proof now)
    (anomaly/anomaly :invalid-input (translate :invalid) {})))
