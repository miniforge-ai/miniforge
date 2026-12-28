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
(ns ai.miniforge.sandbox-lifecycle.start
  "Bind the first create observation to the durable admission."
  (:require
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.service :as service]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} valid?
  (let [ref-id [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]
    (m/validator
     [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
      [:map {:closed true}
       [:tenant :uuid] [:operation :uuid] [:event :uuid] [:request :uuid]
       [:producer ref-id] [:policy ref-id]
       [:digest [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]])))

(defn ^{:stratum 0} requested [scope {:keys [event request producer policy digest]} at recorded]
  (assoc scope "eventId" (str event) "type" "sandbox.requested" "position" 1
         "producer" producer "occurredAt" at "recordedAt" recorded
         "payload" {"action" "create" "requestRef" (str request)
                    "policyRevision" policy "intentDigest" digest}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create! [ports {:keys [tenant operation] :as facts} admitted now]
  (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}]
    (service/change!
     ports scope
     (fn [db custody row]
       (let [{:keys [projection state]} (:ledger/entry row)
             at (or (some-> admitted str) (:requestedAt projection) (str now))
             ;; A retry reproduces the signed event even after payload expiry.
             recorded (if projection (:request-recorded-at state (:requestedAt projection)) (str now))
             initial {:action "create" :state "admitted" :requestedAt at :changedAt at}]
         ;; Only a new observation uses the current clock. A retry may follow clock correction.
         (when (if projection
                 (= at (:requestedAt projection))
                 (or (nil? admitted) (not (.isAfter ^Instant admitted now))))
           (audit/save! db custody scope row (requested scope facts at recorded) (or projection initial))))))))
