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
(ns ai.miniforge.sandbox-lifecycle.action-record
  "Retain signed data actions and check visibility before reporting conflicts."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.action-index :as index]
   [ai.miniforge.sandbox-lifecycle.action-journal :as journal]
   [ai.miniforge.sandbox-lifecycle.fence :as fence]
   [ai.miniforge.sandbox-lifecycle.inspection-schema :as schema]
   [slingshot.slingshot :refer [try+]])
  (:import (java.security MessageDigest)
           (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [{:keys [^ReentrantLock fence]}]
  (and (.isHeldByCurrentThread fence) (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} proposal [{:keys [actor]} row intent]
  (let [now ((:clock actor))
        data (assoc intent :attempt 1 :lease (:lease row) :project (get-in row [:object :project]))
        bytes (signing/canonical-bytes data)]
    (when (instance? Instant now)
      (assoc data :operation-id (random-uuid) :task-id (random-uuid) :event-id (random-uuid)
             :correlation (random-uuid) :requested-at (str now)
             :revision (get-in actor [:snapshot :revision]) :mapping-revision (get-in actor [:snapshot :mapping-revision])
             :digest (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes)))))))

(defn- ^{:stratum 0} read-back! [db key {:keys [custody expected]} row]
  (let [{:ledger/keys [entry revision]} row
        {:keys [request signature]} entry]
    (when (and (= 1 revision) (map? request) (uuid? (:operation-id request))
               (= entry {:request request :signature signature})
               (signing/signed? custody [expected key 1 request] signature)
               (= row (store/confirm-entry! db key row)))
      request)))

(defn- ^{:stratum 0} decision [actor read! request]
  (case (read! actor request)
    :allow (:operation-id request)
    :deny :not-found
    :unavailable))

(defn- ^{:stratum 0} actor-id [{:keys [principal caller session snapshot]}]
  (let [who (:principal/id principal)]
    {:principal who :session session :caller caller :tenant (:tenant snapshot)
     :person (get-in snapshot [:controllers who])}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} remember! [db key {:keys [custody expected] :as config} request]
  (let [value [expected key 1 request]
        signature (signing/sign custody value)
        entry {:request request :signature signature}]
    (when (and (map? signature) (signing/signed? custody value signature) (held? config)
               (= {:ledger/revision 1} (store/write-entry! db key nil entry))
               (= request (read-back! db key config {:ledger/revision 1 :ledger/entry entry})))
      (:operation-id request))))

(defn- ^{:stratum 1} check-new! [{:keys [actor approve! read!] :as config} id row intent]
  (let [checked (schema/checked-row id actor row)
        status (if checked (fence/check-fence (:action intent) actor checked (:request intent)) :not-found)
        item (when (= :matched status) (proposal config checked intent))
        allowed (when (and item (held? config)) (approve! actor item))
        visible (when (= :allow allowed) (decision actor read! item))]
    (cond
      (not= :matched status) status
      (= :deny allowed) :forbidden
      (uuid? visible) item
      :else (or visible :unavailable))))

(defn- ^{:stratum 1} existing! [db key {:keys [actor read!] :as config} intent row]
  (let [item (read-back! db key config row)
        visible (when (= (:identity intent) (:identity item)) (decision actor read! item))]
    (cond
      (nil? item) :unavailable
      (nil? visible) :not-found
      (not (uuid? visible)) visible
      (= intent (select-keys item (keys intent))) visible
      :else :conflict)))

(defn- ^{:stratum 1} begin! [db key {:keys [actor] :as config} journal id op]
  (let [item (read-back! db key config (store/read-entry db key))
        now ((:clock actor))]
    (when (and (= op (:operation-id item)) (uuid? (:event-id item)) (uuid? (:task-id item))
               (instance? Instant now) (held? config)
               (= key (index/lookup! db config journal (second key) op key)) (held? config))
      (journal/publish! journal id item now))))

(defn ^{:stratum 1} authorized! [{:keys [directory expected actor read!] :as config} journal op]
  (try+
    (let [who (actor-id actor)
          db (ledger/pin-store (ledger/file-ledger directory) expected)
          key (when (ledger/durable? db) (index/lookup! db config journal (:tenant who) op nil))
          item (when (vector? key) (read-back! db key config (store/read-entry db key)))
          visible (cond
                    (= key :not-found) :not-found
                    (not= op (:operation-id item)) :unavailable
                    (not= who (:identity item)) :not-found
                    (not (held? config)) :unavailable
                    :else (decision actor read! item))]
      (cond
        (not (held? config)) :unavailable
        (= op visible) item
        :else visible))
    (catch java.io.IOException _ :unavailable)))

(defn- ^{:stratum 1} recorded! [{:keys [directory expected actor] :as config} journal op]
  (let [identity (actor-id actor)
        db (ledger/pin-store (ledger/file-ledger directory) expected)
        key (when (ledger/durable? db) (index/lookup! db config journal (:tenant identity) op nil))
        item (when (vector? key) (read-back! db key config (store/read-entry db key)))]
    (when (and (= op (:operation-id item)) (= identity (:identity item))
               (= (:revision item) (get-in actor [:snapshot :revision]))
               (= (:mapping-revision item) (:policy-revision config))
               (= (:plan-digest config) (:plan-digest item)) (held? config))
      item)))

(defn- ^{:stratum 1} current? [{:keys [actor] :as config} journal id row {:keys [action request] :as item} mode]
  (let [clock (:clock actor)
        before (clock)
        ordered (fn []
                  (let [after (clock)]
                    (when (and (instance? Instant after) (not (.isBefore ^Instant after before))) after)))]
    (and (instance? Instant before) (held? config)
         (if (= :settle mode)
           (journal/settling? journal id item before)
           (journal/matches? journal id item before (= mode :claimed)))
         (held? config)
         (= :matched (fence/check-fence action (assoc actor :clock ordered) row request))
         (held? config)
         (or (not= mode :claim) (journal/claim! journal id item before))
         (held? config))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submit! [{:keys [directory expected actor plan-digest] :as config} id row request action journal]
  (try+
    (let [identity (actor-id actor)
          key [:sandbox/standalone (:tenant identity) (:caller identity) action (:key request)]
          intent {:identity identity :action action :request request :plan-digest plan-digest}
          db (ledger/pin-store (ledger/file-ledger directory) expected)
          prior (when (ledger/durable? db) (store/read-entry db key))
          fresh (when (= store/absent prior) (check-new! config id row intent))
          result (cond
                   (map? fresh) (remember! db key config fresh)
                   fresh fresh
                   :else (existing! db key config intent prior))
          answer (if (and journal (uuid? result) (held? config))
                   (begin! db key config journal id result)
                   result)]
      (if (and answer (held? config)) answer :unavailable))
    (catch java.io.IOException _ :unavailable)))

(defn ^{:stratum 2} confirm! [{:keys [actor approve! read!] :as config} journal row op mode]
  (try+
    (let [id (str (get-in row [:object :id]))
          checked (schema/checked-row id actor row)
          {:keys [action request] :as item} (when checked (recorded! config journal op))]
      (when (and (#{:inspect :claim :claimed :settle} mode) item (= (:project item) (get-in checked [:object :project]))
                 (= (:lease item) (:lease checked))
                 (= action (schema/resolve-action id request))
                 (= op (decision actor read! item)) (held? config)
                 (= :allow (approve! actor item)) (held? config)
                 (current? config journal id checked item mode))
        item))
    (catch java.io.IOException _ nil)))

(comment (held? {:fence (ReentrantLock.)}))
