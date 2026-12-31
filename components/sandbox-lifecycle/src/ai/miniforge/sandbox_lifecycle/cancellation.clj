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
(ns ai.miniforge.sandbox-lifecycle.cancellation
  "Resolve cancellation under the dispatch and completion lock."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.command :as command]
   [ai.miniforge.sandbox-lifecycle.recording :as recording]
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (record? value)) (not (sorted? value))))

(defn- ^{:stratum 0} timely? [now state projection]
  (let [instant (when (instance? Instant now) (timestamp/utc (str now)))
        event (peek (:events state))
        times [(:changedAt projection) (get event "occurredAt") (get event "recordedAt")]
        stamps (mapv timestamp/utc times)]
    (and instant (every? some? stamps) (every? #(not (neg? (compare instant %))) stamps))))

(defn- ^{:stratum 0} subject [{:keys [tenant]} target]
  {"version" "1.0" "tenantId" (str tenant) "operationId" (str target)})

(defn- ^{:stratum 0} active? [{:keys [action state]}]
  (and (#{"create" "reset" "clone"} action)
       (#{"admitted" "provisioning" "seeding" "verifying"} state)))

(defn- ^{:stratum 0} approved? [decision]
  (and (map? decision) (not (record? decision)) (not (sorted? decision))
       (= #{:decision :project :policy-revision} (set (keys decision)))
       (uuid? (:decision decision)) (uuid? (:project decision)) (pos-int? (:policy-revision decision))))

(defn- ^{:stratum 0} existing [scope requests]
  (some #(when (= scope (select-keys % [:caller :key])) %) requests))

(defn ^{:stratum 0} lookup [target _ requests]
  (if (some #(= target (:target %)) requests) :requested :clear))

(defn- ^{:stratum 0} visible [ports actor target record]
  (let [answer ((:read! actor) target record)]
    (cond
      (not (log/held? ports)) :unavailable
      (= :deny answer) :not-found
      (= :allow answer) :allow
      :else :unavailable)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} intent [actor {:keys [path key body] :as request}]
  (let [[_ text] (when (string? path) (re-matches #"/v1/operations/([0-9a-f-]{36})/cancel" path))
        target (some-> text parse-uuid)]
    (when (and target (= text (str target)) (= 3 (count request))
               (string? key) (re-matches #"[a-zA-Z0-9_-]{1,128}" key)
               (plain? body) (plain? (get body "arguments")) ((command/validators "cancel") body))
      (assoc (select-keys actor [:tenant :caller :principal :session]) :key key :target target
             :revision (get-in body ["arguments" "operationRevision"])))))

(defn- ^{:stratum 1} accept! [{:keys [db custody capacity] :as ports} actor intent requests row]
  (let [{:keys [target revision]} intent
        {:keys [state projection]} (:ledger/entry row)
        decision ((:control! actor) target projection)
        now (when (log/held? ports) ((:clock actor)))
        record (assoc intent :operation (random-uuid) :decision decision :at (str now))]
    (cond
      (not (log/held? ports)) :unavailable
      (= :deny decision) :forbidden
      (not (approved? decision)) :unavailable
      (or (not= revision (:revision state)) (not (active? projection))
          (= :requested (lookup target ports requests))) :conflict
      (or (>= (count requests) capacity) (not (timely? now state projection))) :unavailable
      (not= row (recording/load! db custody (subject ports target))) :unavailable
      (log/publish! ports (conj requests record)) (:operation record)
      :else :unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request! [actor {:keys [target] :as intent} {:keys [db custody] :as ports} requests]
  (let [prior (existing (select-keys intent [:caller :key]) requests)
        original (or (:target prior) target)
        nested (some #(when (= original (:operation %)) %) requests)
        permission (visible ports actor original (or prior nested))
        row (when (and (= :allow permission) (nil? prior) (nil? nested))
              (recording/load! db custody (subject ports target)))]
    (cond
      (not= :allow permission) permission
      prior (if (= intent (select-keys prior (keys intent))) (:operation prior) :conflict)
      ;; The register can outlive the reply or precede event publication.
      nested :conflict
      (= store/absent row) :not-found
      (or (anomaly/anomaly? row) (not (log/held? ports))) :unavailable
      :else (accept! ports actor intent requests row))))
