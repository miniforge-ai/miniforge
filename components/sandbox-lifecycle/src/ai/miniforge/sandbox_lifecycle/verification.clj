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
(ns ai.miniforge.sandbox-lifecycle.verification
  "Check the admitted attempt and the exact published evidence before completion."
  (:require
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.service :as service]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} proof?
  (m/validator
   [:and [:fn #(and (map? %) (not (sorted? %)) (not (record? %)))]
    [:map {:closed true} [:verifier :uuid] [:evidence :uuid] [:status [:enum :passed :failed :unrun]]]]))

(defn- ^{:stratum 0} context [scope facts attempt receipt proof]
  {:scope scope :facts facts :attempt attempt :target (str (:environment-id receipt))
   :receipt receipt :proof proof :result (if (= :passed (:status proof)) "ready" "failed")})

(defn- ^{:stratum 0} event [{:keys [scope facts attempt target proof result]} position at]
  (assoc scope "eventId" (settlement/event-id facts position attempt)
         "position" position "occurredAt" at "recordedAt" at "producer" (:producer facts)
         "environmentId" target "type" (if (= 6 position) "sandbox.verified" "sandbox.transition")
         "payload" (case position
                     5 {"from" "seeding" "to" "verifying" "revision" 4 "attemptRef" (str attempt)}
                     6 {"verifierRef" (str (:verifier proof)) "evidenceRef" (str (:evidence proof))
                        "checkId" "orders-local-v1" "status" (name (:status proof))}
                     7 {"from" "verifying" "to" result "revision" 5 "attemptRef" (str attempt)})))

(defn- ^{:stratum 0} view [{:keys [result target]} position stamps requested]
  (let [index (if (= 6 position) 4 (dec position))]
    {:action "create" :environmentId target :requestedAt requested :changedAt (get stamps index)
     :state (case position 4 "seeding" (5 6) "verifying" 7 result)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} valid? [step proof]
  (case step
    :begin (nil? proof)
    (:observe :finish) (proof? proof)
    false))

(defn- ^{:stratum 1} consistent? [{:keys [scope facts attempt receipt] :as check} projection events stamps]
  (let [high (count events)]
    (and (settlement/acquired? scope facts attempt receipt (:requestedAt projection) events)
         (every? (fn [i] (= (get events i) (event check (inc i) (get stamps i)))) (range 4 high))
         (= projection (view check high stamps (get-in events [0 "occurredAt"]))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record! [ports {:keys [operation tenant] :as facts} attempt receipt step proof now]
  (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}
        position (case step :begin 5 :observe 6 :finish 7)
        check (context scope facts attempt receipt proof)]
    (service/change!
     ports scope
     (fn [db custody row]
       (let [entry (:ledger/entry row)
             {:keys [high revision events] :as state} (:state entry)
             stamps (mapv #(get % "recordedAt") events)]
         (when (and (= 1 (:first state)) (or (= high position) (= high (dec position)))
                    (= high (:ledger/revision row) (count stamps))
                    (= revision (case high 4 3 (5 6) 4 7 5))
                    (settlement/ordered? (conj stamps (str now)))
                    (consistent? check (:projection entry) events stamps))
           (let [times (conj stamps (str now))
                 item (event check position (get times (dec position)))]
             (audit/save! db custody scope row item (view check position times (get-in events [0 "occurredAt"]))))))))))

(defn ^{:stratum 2} completed? [scope facts attempt receipt proof projection events]
  (let [stamps (mapv #(get % "recordedAt") events)
        check (context scope facts attempt receipt proof)]
    (and (= 7 (count events)) (= :passed (:status proof)) (settlement/ordered? stamps)
         (consistent? check projection events stamps))))
