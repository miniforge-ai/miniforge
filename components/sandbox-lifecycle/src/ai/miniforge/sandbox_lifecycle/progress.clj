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
(ns ai.miniforge.sandbox-lifecycle.progress
  "Record a create step under the controller's transition and authorization fence."
  (:require
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.service :as service]
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} valid?
  (m/validator
   [:and [:fn #(and (map? %) (not (sorted? %)) (not (record? %)))]
    [:map {:closed true}
     [:event :uuid] [:attempt :uuid] [:revision [:int {:min 1 :max 9007199254740990}]]
     [:at [:fn #(instance? Instant %)]]
     [:from :string] [:to :string]
     [:target {:optional true} [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]]]))

(defn- ^{:stratum 0} step? [{:keys [from to target]}]
  ;; A failure can reach the controller before or after allocation.
  ;; Readiness needs separate evidence and cannot be set here.
  (case from
    "admitted" (and (nil? target) (#{"provisioning" "failed" "refused"} to))
    "provisioning" (or (= "failed" to) (and target (= "seeding" to)))
    "seeding" (and target (#{"verifying" "failed"} to))
    "verifying" (and target (= "failed" to))
    false))

(defn- ^{:stratum 0} transition [scope producer position {:keys [event attempt revision at from to target]}]
  (cond-> (assoc scope "eventId" (str event) "type" "sandbox.transition" "position" position
                 "producer" producer "occurredAt" (str at) "recordedAt" (str at)
                 "payload" {"from" from "to" to "revision" (inc revision) "attemptRef" (str attempt)})
    target (assoc "environmentId" target)))

(defn- ^{:stratum 0} event-id [{:keys [tenant operation]} position attempt]
  (let [key (str "sandbox/1.0/" tenant "/" operation "/" position "/" attempt)]
    (java.util.UUID/nameUUIDFromBytes (.getBytes key "UTF-8"))))

(defn- ^{:stratum 0} ordered? [times]
  (let [keys (mapv timestamp/utc times)]
    (and (every? some? keys) (every? #(not (pos? %)) (map compare keys (rest keys))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} allowed [scope facts attempt at]
  (assoc scope "eventId" (str (event-id facts 2 attempt)) "type" "sandbox.decided" "position" 2
         "producer" (:producer facts) "occurredAt" at "recordedAt" at
         "payload" {"decision" "allow" "reasonCode" "authorized" "decisionRef" (str (:operation facts))}))

(defn- ^{:stratum 1} record! [db custody row scope facts {:keys [revision from to at target] :as step}]
  (let [{:keys [state projection]} (:ledger/entry row)
        prior (:revision state)
        requested (:requestedAt projection)
        recorded (:request-recorded-at state requested)
        replay? (= (inc revision) prior)]
    ;; Reproduce the signed admission digest even after the payload expires.
    (when (and state (step? step)
               (ordered? [recorded (str at)])
               (= state (window/append state (start/requested scope facts requested recorded))))
      (let [position (if replay? (:high state) (inc (:high state)))
            event (transition scope (:producer facts) position step)]
        (cond
          ;; At the existing high position save! can only confirm the exact digest.
          (and replay? (= to (:state projection)))
          (audit/save! db custody scope row event projection)

          (and (= 1 (:first state)) (= revision prior) (= from (:state projection)))
          (let [view (cond-> (assoc projection :state to :changedAt (str at))
                       target (assoc :environmentId target))]
            (audit/save! db custody scope row event view)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create! [ports {:keys [tenant operation] :as facts} step]
  (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}]
    (service/change! ports scope #(record! %1 %2 %3 scope facts step))))

(defn ^{:stratum 2} provision! [ports {:keys [tenant operation] :as facts} attempt now phase]
  (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}]
    (service/change!
     ports scope
     (fn [db custody row]
       (let [{:keys [state projection]} (:ledger/entry row)
             {:keys [revision high events]} state
             requested (:requestedAt projection)
             recorded (:request-recorded-at state requested)
             decision (second events)
             at (if decision (get decision "recordedAt") (str now))
             observation (allowed scope facts attempt at)
             started (if (= 2 revision) (:changedAt projection) (str now))]
         ;; Accept only the retained, exact prefix. Retrying at a later
         ;; time must reproduce the original observation and projection.
         (when (and (= 1 (:first state)) (= high (count events))
                    (= (start/requested scope facts requested recorded) (first events))
                    (ordered? [requested recorded at started (str now)]))
           (case phase
             :before-launch
             (when (and (= 2 (:ledger/revision row) high) (= 1 revision)
                        (= decision observation) (= "admitted" (:state projection)))
               {:ledger/revision 2})
             :decision
             (when (and (= 1 revision) (#{1 2} high) (= "admitted" (:state projection)))
               (audit/save! db custody scope row observation projection))
             :transition
             (when (and (= decision observation) (#{1 2} revision) (= high (inc revision)))
               (record! db custody row scope facts
                        {:event (event-id facts 3 attempt) :attempt attempt :at started
                         :revision 1 :from "admitted" :to "provisioning"})))))))))
