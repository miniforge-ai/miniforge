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
(ns ai.miniforge.job-run.provider-control-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-run.fixtures :as f]
   [ai.miniforge.job-run.interface :as run]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} policy "policy-r42")

(defn- ^{:stratum 0} refused? [answer]
  (= :anomalies.job-run/invalid-control-proof (anomaly/subtype answer)))

(defn- ^{:stratum 0} proof [run queued]
  {:proof/run-id (:run/id run) :proof/control-id (:event/control-id queued)
   :proof/attempt (:run/attempt run) :proof/receipt-id (random-uuid) :proof/sha256 f/digest
   :proof/intent-hash (hash/content-hash (:event/control-intent queued))})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} queue [running kind]
  (let [id (random-uuid)
        decision (when (= :approval-decision kind) :approve)
        expected (cond-> {:job-revision (:run/revision running)}
                   decision (assoc :approval-id (random-uuid) :policy-revision policy))
        request {:control-id id :kind kind :api-version "1.0" :expected expected
                 :payload (case kind :input {:value "sample"} :approval-decision {:decision decision} {})}
        intent {:intent/request request :intent/policy-revision policy
                :intent/tenant-id (random-uuid) :intent/principal-id (random-uuid)}]
    (cond-> (f/event :control :queued :event/control-id id :event/kind kind
                     :event/control-intent intent :event/provider-control? true)
      decision (assoc :event/decision decision))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} provider-proof-applies-and-verifies-one-control
  (let [running (f/run-through [(f/event :execution :running)])]
    (doseq [kind [:input :approval-decision :cancel]]
      (let [queued (queue running kind)
            id (:event/control-id queued)
            before (run/transition running queued)
            receipt (proof before queued)
            bare (f/event :control :applied :event/control-id id)
            event (assoc bare :event/control-proof receipt)
            applied (run/transition before event)
            verify (assoc event :event/to :verified)
            verified (run/transition applied verify)]
        (is (refused? (run/transition before bare)))
        (doseq [[field value] [[:proof/run-id (random-uuid)] [:proof/control-id (random-uuid)]
                               [:proof/attempt 0] [:proof/intent-hash f/digest]]]
          (is (refused? (run/transition before (assoc-in event [:event/control-proof field] value)))))
        (is (= :applied (get-in applied [:run/controls id :state])))
        (is (= (if (= kind :cancel) :cancelled :running) (get-in (run/job applied) [:execution :state])))
        (is (= (inc (:run/revision before)) (:run/revision applied)))
        (is (= (run/event-record bare) (run/event-record event)))
        (is (= :verified (get-in verified [:run/controls id :state])))
        (is (= receipt (get-in verified [:run/controls id :control-proof])))
        (is (refused? (run/transition applied (assoc-in verify [:event/control-proof :proof/receipt-id] (random-uuid)))))))))

(deftest ^{:stratum 2} a-legacy-control-cannot-borrow-a-new-proof
  (let [running (f/run-through [(f/event :execution :running)])
        event (queue running :input)
        queued (run/transition running (dissoc event :event/provider-control?))
        apply (f/event :control :applied :event/control-id (:event/control-id event)
                       :event/control-proof (proof queued event))]
    (is (refused? (run/transition queued apply)))
    (is (= :applied (get-in (run/transition queued (dissoc apply :event/control-proof))
                            [:run/controls (:event/control-id event) :state])))))

(deftest ^{:stratum 2} a-valid-cancel-receipt-can-coexist-with-the-workers-terminal-outcome
  (let [running (f/run-through [(f/event :execution :running)])
        event (queue running :cancel)
        queued (run/transition running event)
        id (:event/control-id event)
        apply (f/event :control :applied :event/control-id id :event/control-proof (proof queued event))]
    (doseq [state [:completed :failed]]
      (let [finished (run/transition queued (f/event :execution state))
            applied (run/transition finished apply)
            verified (run/transition applied (assoc apply :event/to :verified))]
        (is (= state (get-in (run/job applied) [:execution :state])))
        (is (= :applied (get-in applied [:run/controls id :state])))
        (is (= state (get-in (run/job verified) [:execution :state])))
        (is (= :verified (get-in verified [:run/controls id :state])))))))

(deftest ^{:stratum 2} a-previously-applied-approval-can-be-verified-after-the-worker-starts
  (let [admitted (f/run-through [])
        event (queue admitted :approval-decision)
        queued (run/transition admitted event)
        id (:event/control-id event)
        apply (f/event :control :applied :event/control-id id :event/control-proof (proof queued event))
        applied (run/transition queued apply)
        running (run/transition applied (f/event :execution :running))
        verify (assoc apply :event/to :verified)
        verified (run/transition running verify)
        recovered (run/transition (run/transition queued (f/event :execution :running)) apply)]
    (is (= 1 (:run/attempt verified)))
    (is (= :verified (get-in verified [:run/controls id :state])))
    (is (= :applied (get-in recovered [:run/controls id :state])))
    (is (= :verified (get-in (run/transition recovered verify) [:run/controls id :state])))))

(comment
  (provider-proof-applies-and-verifies-one-control))
