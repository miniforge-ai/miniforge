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

(defn- ^{:stratum 0} allowed [scope id {:keys [action correlation]} now event-id]
  (assoc scope
         (if (= :sandbox/clone action) "sourceEnvironmentId" "environmentId") id
         "position" 2 "type" "sandbox.decided" "occurredAt" (str now) "recordedAt" (str now)
         "eventId" event-id "producer" "controller"
         "payload" {"decision" "allow" "reasonCode" "authorized" "decisionRef" (str correlation)}))

(defn- ^{:stratum 0} reserve! [db custody row scope event]
  (let [view (get-in row [:ledger/entry :projection])
        saved (audit/save! db custody scope row event view)
        fresh (when (= {:ledger/revision 2} saved) (audit/load! db custody scope))
        events (get-in row [:ledger/entry :state :events])]
    (when (and (= 2 (:ledger/revision fresh))
               (= view (get-in fresh [:ledger/entry :projection]))
               (= (conj events event) (get-in fresh [:ledger/entry :state :events])))
      saved)))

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

(defn- ^{:stratum 1} prefix? [row scope id item now claimed?]
  (let [{:keys [projection state]} (:ledger/entry row)
        at (:request-recorded-at state (:requested-at item))
        event (observation scope id at item)
        decision (second (:events state))
        recorded (get decision "recordedAt")
        expected (if claimed? 2 1)]
    (and (= expected (:ledger/revision row) (:high state)) (= 1 (:first state))
         (instance? Instant now) (not (.isBefore ^Instant now (Instant/parse at)))
         (= (initial item id) projection)
         (if claimed?
           (and (string? recorded) (not (.isBefore (Instant/parse recorded) (Instant/parse at)))
                (not (.isBefore ^Instant now (Instant/parse recorded)))
                (= [event (allowed scope id item recorded (get decision "eventId"))] (:events state)))
           (= [event] (:events state))))))

(defn ^{:stratum 1} decided? [row scope id item now]
  (let [{:keys [events high first]} (get-in row [:ledger/entry :state])
        recorded (get-in events [1 "recordedAt"])]
    (and (= 1 first) (= high (:ledger/revision row) (count events)) (<= 2 high 5)
         (instance? Instant now) (string? recorded)
         (= (observation scope id (get-in events [0 "recordedAt"]) item) (get events 0))
         (= (allowed scope id item recorded (get-in events [1 "eventId"])) (get events 1))
         (not (.isBefore (Instant/parse recorded) (Instant/parse (get-in events [0 "recordedAt"]))))
         (not (.isBefore ^Instant now (Instant/parse recorded))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} matches? [journal id {:keys [operation-id identity] :as item} now claimed?]
  (let [scope {"version" "1.0" "tenantId" (str (:tenant identity)) "operationId" (str operation-id)}
        expected {:ledger/revision (if claimed? 2 1)}
        inspect! (fn [_ _ row] (when (prefix? row scope id item now claimed?) expected))]
    (= expected (service/change! journal scope inspect!))))

(defn ^{:stratum 2} claim! [journal id {:keys [operation-id identity] :as item} now]
  (let [scope {"version" "1.0" "tenantId" (str (:tenant identity)) "operationId" (str operation-id)}
        event (allowed scope id item now (str (random-uuid)))
        install! (fn [db custody row]
                   (when (prefix? row scope id item now false)
                     (reserve! db custody row scope event)))]
    (= {:ledger/revision 2} (service/change! journal scope install!))))

(defn ^{:stratum 2} settling? [journal id {:keys [operation-id identity] :as item} now]
  (let [scope {"version" "1.0" "tenantId" (str (:tenant identity)) "operationId" (str operation-id)}
        inspect! (fn [_ _ row]
                   (when (decided? row scope id item now) (select-keys row [:ledger/revision])))]
    (pos-int? (:ledger/revision (service/change! journal scope inspect!)))))

(comment (initial {} nil))
