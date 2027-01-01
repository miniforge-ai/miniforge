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
(ns ai.miniforge.sandbox-lifecycle.removed-stop
  "Close a stopped create only after verified removal of the acquired allocation."
  (:require
   [ai.miniforge.sandbox-lifecycle.cancellation-journal :as journal]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.early-stop :as stop]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [ai.miniforge.sandbox-lifecycle.window :as window]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observations [scope record environment index at reference]
  (let [id (get-in record [:decision :decision])
        emit (fn [n type payload]
               (assoc scope "eventId" (settlement/event-id (assoc record :operation (:target record)) n id)
                      "producer" "controller" "environmentId" environment "position" n
                      "type" type "payload" payload "occurredAt" at "recordedAt" at))]
    [(assoc (emit (inc index) "sandbox.cleanup"
                  {"resourceRef" environment "status" "confirmed" "observationRef" reference})
            "leaseGeneration" 1)
     (emit (+ index 2) "sandbox.transition"
           {"from" (case index 3 "provisioning" 4 "seeding" "verifying") "to" "cancelled"
            "revision" (if (< index 5) 4 5) "attemptRef" (str id)})]))

(defn- ^{:stratum 0} boundary [record events]
  (case (:revision record)
    2 3
    3 4
    4 (if (= "sandbox.verified" (get-in events [5 "type"])) 6 5)
    nil))

(defn- ^{:stratum 0} write! [{:keys [db custody] :as ports} scope row event projection]
  (let [state (get-in row [:ledger/entry :state])
        high (:high state)
        n (get event "position")]
    (cond
      (not (log/held? ports)) nil
      (>= high n) (when (= state (window/append state event)) row)
      (= {:ledger/revision n} (audit/save! db custody scope row event projection))
      (let [confirmed (audit/load! db custody scope)]
        (when (and (log/held? ports) (= n (:ledger/revision confirmed))
                   (= projection (get-in confirmed [:ledger/entry :projection]))
                   (= event (get-in confirmed [:ledger/entry :state :events (dec n)])))
          confirmed)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sequence-for [scope record facts environment state observation now]
  (let [{:keys [events high]} state
        n (boundary record events)
        transition (when n (get events (min 4 (dec n))))
        request (first events)
        prior (get events n)
        ref (get-in prior ["payload" "observationRef"] (str observation))
        at (get prior "recordedAt" (str now))
        origin (case n 3 "provisioning" 4 "seeding" (5 6) "verifying" nil)]
    (when (and n (= 1 (:first state)) (= high (count events)) (<= n high (+ n 2))
               (settlement/provisioned? scope facts (:request facts) (get request "occurredAt") events)
               (or (= 3 n)
                   (settlement/acquired? scope facts (:request facts)
                                         {:environment-id (parse-uuid environment) :outcome :acquired}
                                         (get request "occurredAt") events))
               (= origin (get-in transition ["payload" "to"]))
               (every? #(= environment (get % "environmentId")) (subvec events 3 n))
               (= ref (str (parse-uuid ref)))
               ;; Verification can arrive on either side of cancellation at revision four.
               (settlement/ordered? [(get transition "recordedAt") (:at record) at])
               (settlement/ordered? (into (mapv #(get % "recordedAt") (subvec events 0 n))
                                          [at (str now)])))
      (let [view {:action "create" :state origin :requestedAt (get request "occurredAt")
                  :changedAt (get transition "recordedAt")}
            base (cond-> view (> n 3) (assoc :environmentId environment))
            seen (assoc base :environmentId environment)
            end (assoc seen :state "cancelled" :changedAt at)
            offset (- high n)
            revision (if (< n 5) 3 4)]
        {:expected ([base seen end] offset)
         :revision ([(:revision record) revision (inc revision)] offset)
         :events (observations scope record environment n at ref)
         :observed seen :terminal end :at at}))))

(defn- ^{:stratum 1} persist! [ports scope row {:keys [expected events revision observed terminal at]}]
  (let [{:keys [state projection]} (:ledger/entry row)
        [proof end] events]
    (when (and expected (= (:high state) (:ledger/revision row)) (= projection expected) (= revision (:revision state)))
      (when-let [with-proof (write! ports scope row proof observed)]
        (when (write! ports scope with-proof end terminal) at)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settle! [facts environment observation now {:keys [db tenant custody] :as ports} requests]
  (let [id (:operation facts)
        record (some #(when (= id (:target %)) %) requests)
        scope {"version" "1.0" "tenantId" (str tenant) "operationId" (str id)}
        row (when (and record (= (:operation record) (journal/publish! ports record)))
              (audit/load! db custody scope))
        state (get-in row [:ledger/entry :state])
        steps (when state (sequence-for scope record facts (str environment) state observation now))
        at (when steps (persist! ports scope row steps))]
    (when (and at (log/held? ports)
               (stop/finish! ports (assoc record :at at) (:operation record) "cancel" 3 "succeeded"))
      :cancelled)))
