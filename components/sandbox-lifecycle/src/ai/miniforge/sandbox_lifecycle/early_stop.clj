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
(ns ai.miniforge.sandbox-lifecycle.early-stop
  "Close only an original create that has never reached the dispatch decision."
  (:require
   [ai.miniforge.sandbox-lifecycle.cancellation-journal :as journal]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [ai.miniforge.sandbox-lifecycle.window :as window]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} terminal [scope {:keys [decision at] :as record} position outcome]
  (let [attempt (:decision decision)]
    (assoc scope "producer" "controller" "type" "sandbox.transition" "position" position
           "eventId" (settlement/event-id (assoc record :operation (get scope "operationId")) position attempt)
           "occurredAt" at "recordedAt" at
           "payload" {"from" "admitted" "to" outcome "revision" 2 "attemptRef" (str attempt)})))

(defn- ^{:stratum 0} initial? [state action at]
  (let [event (first (:events state))
        ref (get-in event ["payload" "requestRef"])]
    (and (= "sandbox.requested" (get event "type")) (= 1 (get event "position"))
         (= at (get event "occurredAt")) (= action (get-in event ["payload" "action"]))
         (not-any? #(contains? event %) ["sourceEnvironmentId" "environmentId" "leaseGeneration"])
         (string? ref) (= 36 (count ref)) (= ref (str (parse-uuid ref))))))

(defn- ^{:stratum 0} confirmed? [ports row event view]
  (let [state (get-in row [:ledger/entry :state])]
    (and (log/held? ports) (= (:high state) (get event "position")) (= 2 (:revision state))
         (= view (get-in row [:ledger/entry :projection]))
         (= state (window/append state event)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finish! [{:keys [db custody tenant] :as ports} record id action position outcome]
  (let [scope {"version" "1.0" "tenantId" (str tenant) "operationId" (str id)}
        row (audit/load! db custody scope)
        {:keys [state projection]} (:ledger/entry row)
        initial {:action action :state "admitted" :requestedAt (:requestedAt projection) :changedAt (:requestedAt projection)}
        view (assoc initial :state outcome :changedAt (:at record))
        event (terminal scope record position outcome)]
    (cond
      (not (log/held? ports)) false
      (confirmed? ports row event view) true
      (not (and (= initial projection) (= 1 (:revision state))
                (= (dec position) (:ledger/revision row) (:high state))
                (initial? state action (:requestedAt initial)))) false
      (= {:ledger/revision position} (audit/save! db custody scope row event view))
      (confirmed? ports (audit/load! db custody scope) event view)
      :else false)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settle! [target ports requests]
  (let [{:keys [operation revision] :as record} (some #(when (= target (:target %)) %) requests)]
    (if (and (= 1 revision) (= operation (journal/publish! ports record))
             (finish! ports record target "create" 2 "cancelled")
             (finish! ports record operation "cancel" 3 "succeeded"))
      :cancelled
      :unavailable)))
