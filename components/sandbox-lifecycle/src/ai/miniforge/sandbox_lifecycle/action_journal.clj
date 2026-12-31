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
(ns ai.miniforge.sandbox-lifecycle.action-journal
  "Start the stream from a previously confirmed reset or clone intent."
  (:require
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.service :as service])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} initial [{:keys [action requested-at]} id]
  (cond-> {:state "admitted" :action (name action) :requestedAt requested-at :changedAt requested-at}
    (= :sandbox/reset action) (assoc :environmentId id)))

(defn- ^{:stratum 0} observation [scope id recorded {:keys [action event-id task-id requested-at digest revision mapping-revision]}]
  (assoc scope
         (if (= :sandbox/clone action) "sourceEnvironmentId" "environmentId") id
         "position" 1 "type" "sandbox.requested" "occurredAt" requested-at "recordedAt" recorded
         "eventId" (str event-id) "producer" "controller"
         "payload" {"action" (name action) "requestRef" (str task-id) "intentDigest" digest
                    "policyRevision" (str "policy-" mapping-revision "-relations-" revision)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish! [journal id {:keys [operation-id identity requested-at] :as item} now]
  (let [scope {"version" "1.0" "tenantId" (str (:tenant identity)) "operationId" (str operation-id)}
        write! (fn [db custody row]
                 (let [{:keys [projection state]} (:ledger/entry row)
                       at (if projection (:request-recorded-at state (:requestedAt projection)) (str now))
                       event (observation scope id at item)]
                   (when (and (or projection (not (.isBefore ^Instant now (Instant/parse requested-at))))
                              (or (nil? projection) (contains? (:seen state) (get event "eventId"))))
                     (audit/save! db custody scope row event (or projection (initial item id))))))]
    (when (and (instance? Instant now) (uuid? (:task-id item)) (uuid? (:event-id item))
               (pos-int? (:ledger/revision (service/change! journal scope write!))))
      operation-id)))

(defn ^{:stratum 1} pending? [journal id {:keys [operation-id identity] :as item} now]
  (let [scope {"version" "1.0" "tenantId" (str (:tenant identity)) "operationId" (str operation-id)}
        inspect! (fn [_ _ row]
                   (let [{:keys [projection state]} (:ledger/entry row)
                         at (:request-recorded-at state (:requested-at item))]
                     (when (and (= 1 (:ledger/revision row)) (= 1 (:high state))
                                (instance? Instant now) (not (.isBefore ^Instant now (Instant/parse at)))
                                (= (initial item id) projection)
                                (= [(observation scope id at item)] (:events state)))
                       {:ledger/revision 1})))]
    (= {:ledger/revision 1} (service/change! journal scope inspect!))))
