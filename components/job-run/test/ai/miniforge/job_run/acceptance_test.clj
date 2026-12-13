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
(ns ai.miniforge.job-run.acceptance-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.fixtures :as f]
   [ai.miniforge.job-run.interface :as run]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} policy "policy-r42")

(defn- ^{:stratum 0} refused? [answer]
  (= :anomalies.job-run/invalid-acceptance-proof (anomaly/subtype answer)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} intent [run queued]
  {:intent/request {:api-version "1.0" :kind :acceptance-decision :control-id (:event/control-id queued)
                    :payload {:decision (:event/decision queued)}
                    :expected {:job-revision (:run/revision run) :candidate-hash f/digest :policy-revision policy}}
   :intent/policy-revision policy
   :intent/tenant-id #uuid "00000000-0000-0000-0000-000000000031"
   :intent/principal-id #uuid "00000000-0000-0000-0000-000000000032"})

(defn- ^{:stratum 1} receipt [run queued]
  {:proof/run-id (:run/id run)
   :proof/control-id (:event/control-id queued)
   :proof/receipt-id #uuid "00000000-0000-0000-0000-000000000033"
   :proof/sha256 (apply str (repeat 64 "d"))
   :proof/candidate-hash f/digest
   :proof/policy-revision policy
   :proof/decision (:event/decision queued)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-trusted-receipt-applies-one-exact-decision
  (let [validated (f/run-through (:validated f/paths))]
    (doseq [[decision target] [[:approve :accepted] [:reject :rejected]]]
      (let [queued (f/queue decision)
            control-id (:event/control-id queued)
            before (run/transition validated (assoc queued :event/control-intent (intent validated queued)
                                                     :event/acceptance-protocol :receipt-v1))
            proof (receipt before queued)
            bare (f/control decision :applied)
            event (assoc bare :event/acceptance-proof proof)
            applied (run/transition before event)
            verify (f/control decision :verified :event/acceptance-proof proof)
            verified (run/transition applied verify)]
        (testing "the decision and its receipt are kept in an atomic history entry"
          (is (= :validated (get-in (run/job before) [:domain :state])))
          (is (= target (get-in (run/job applied) [:domain :state])))
          (is (= (inc (:run/revision before)) (:run/revision applied)))
          (is (= (run/next-history-hash (:run/history-hash before) event) (:run/history-hash applied)))
          (is (= :applied (get-in applied [:run/controls control-id :state])))
          (is (= proof (get-in verified [:run/controls control-id :acceptance-proof])))
          (is (= :verified (get-in verified [:run/controls control-id :state])))
          (is (= (run/event-record bare) (run/event-record event))))
        (testing "copied authority, stale references and unproven effects fail"
          (is (refused? (run/transition before bare)))
          (is (refused? (run/transition before (f/event :domain target))))
          (doseq [[key value] [[:proof/run-id (random-uuid)] [:proof/control-id (random-uuid)]
                               [:proof/candidate-hash (:proof/sha256 proof)] [:proof/policy-revision "old"]]]
            (is (refused? (run/transition before (assoc-in event [:event/acceptance-proof key] value)))))
          (is (refused? (run/transition applied (assoc-in verify [:event/acceptance-proof :proof/receipt-id]
                                                         (random-uuid))))))))))

(deftest ^{:stratum 2} test-legacy-durable-intent-replays-without-a-proof
  (let [validated (:validated f/paths)
        run (f/run-through validated)
        queued (f/queue :approve)
        legacy (assoc queued :event/control-intent (intent run queued))
        applied (f/run-through (conj validated legacy (f/event :domain :accepted) (f/control :approve :applied)))
        verified (run/transition applied (f/control :approve :verified))]
    (is (= :accepted (get-in (run/job verified) [:domain :state])))
    (is (= :verified (get-in verified [:run/controls (:event/control-id queued) :state])))))

(comment
  (test-a-trusted-receipt-applies-one-exact-decision))
