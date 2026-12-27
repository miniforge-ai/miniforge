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
(ns ai.miniforge.sandbox-lifecycle.settlement
  "Confirm the acquisition observation and initial assigned target together."
  (:require
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.service :as service]
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} valid?
  (m/validator
   [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
    [:or
     [:map {:closed true} [:operation-id :uuid] [:outcome [:= :failed]]]
     [:map {:closed true} [:operation-id :uuid] [:outcome [:= :acquired]]
      [:environment-id :uuid] [:generation [:and :int [:= 1]]]]]]))

(defn- ^{:stratum 0} provisioned? [scope facts attempt requested events]
  (let [[first-event decision transition] events
        identity (assoc scope "producer" (:producer facts))]
    (and (= first-event (start/requested scope facts requested))
         (= identity (select-keys decision (keys identity)) (select-keys transition (keys identity)))
         (not-any? #(or (contains? % "environmentId") (contains? % "sourceEnvironmentId")) [decision transition])
         (= "sandbox.decided" (get decision "type"))
         (= "allow" (get-in decision ["payload" "decision"]))
         (= (str (:operation facts)) (get-in decision ["payload" "decisionRef"]))
         (= "sandbox.transition" (get transition "type"))
         (= {"from" "admitted" "to" "provisioning" "revision" 2 "attemptRef" (str attempt)}
            (get transition "payload")))))

(defn- ^{:stratum 0} ordered? [times]
  (let [stamps (mapv timestamp/utc times)]
    (and (every? some? stamps) (every? #(not (pos? %)) (map compare stamps (rest stamps))))))

(defn- ^{:stratum 0} observation [scope {:keys [tenant operation producer]} attempt outcome at]
  (let [key (str "sandbox/1.0/" tenant "/" operation "/4/" attempt)
        id (java.util.UUID/nameUUIDFromBytes (.getBytes key "UTF-8"))
        target (:environment-id outcome)]
    (cond-> (assoc scope "eventId" (str id) "type" "sandbox.transition" "position" 4 "producer" producer
                   "occurredAt" at "recordedAt" at
                   "payload" {"from" "provisioning" "to" (if target "seeding" "failed")
                              "revision" 3 "attemptRef" (str attempt)})
      target (assoc "environmentId" (str target) "leaseGeneration" 1))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record! [ports {:keys [tenant operation] :as facts} attempt outcome now]
  (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}]
    (service/change!
     ports scope
     (fn [db custody row]
       (let [{:keys [state projection]} (:ledger/entry row)
             {:keys [revision high events]} state
             requested (:requestedAt projection)
             at (if (= 3 revision) (:changedAt projection) (str now))
             event (observation scope facts attempt outcome at)
             view (cond-> {:state (get-in event ["payload" "to"]) :action "create"
                           :requestedAt requested :changedAt at}
                    (get event "environmentId") (assoc :environmentId (get event "environmentId")))]
         (when (and (= 1 (:first state)) (#{2 3} revision) (= high (count events) (inc revision))
                    (provisioned? scope facts attempt requested events)
                    (ordered? [requested (get-in events [1 "recordedAt"]) (get-in events [2 "recordedAt"]) at (str now)])
                    (if (= 2 revision)
                      (= projection {:action "create" :state "provisioning" :requestedAt requested
                                     :changedAt (get-in events [2 "recordedAt"])})
                      (= projection view)))
           (audit/save! db custody scope row event view)))))))
