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
(ns ai.miniforge.job-run.projection-test
  "A run projects onto job-contract's `Job` record, which the contract
   writes as JSON. Controls are listed in queue order; cancellation follows
   the cancel control that took or last tried effect; cleanup follows the
   environment's release."
  (:require
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.fixtures :as f]
   [ai.miniforge.job-run.interface :as job-run]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} job-after
  [events]
  (job-run/job (f/run-through events)))

(defn ^{:stratum 0} cancel-at
  [state seconds]
  (f/control :cancel state :event/at (f/at seconds)))

(def ^{:stratum 0} ids
  "Three control ids, in ascending order."
  [#uuid "00000000-0000-0000-0000-000000000001"
   #uuid "00000000-0000-0000-0000-000000000002"
   #uuid "00000000-0000-0000-0000-000000000003"])

(defn ^{:stratum 0} queue-at
  "An event queueing cancel `id` `seconds` after t0."
  [id seconds]
  (f/queue :cancel :event/control-id id :event/at (f/at seconds)))

(defn ^{:stratum 0} refuse-at
  [id seconds]
  (f/event :control :refused :event/control-id id :event/at (f/at seconds)))

(defn ^{:stratum 0} environment-at
  "The environment entering `state` `index` + 1 seconds after t0."
  [index state]
  (f/event :environment state :event/at (f/at (inc index))))

(deftest ^{:stratum 0} test-events-are-event-records
  (testing "given every event of a published run and a queued decision → an Event the contract writes"
    (doseq [e (conj (:published f/paths) (f/queue :reject) (f/control :approve :applied))]
      (let [record (job-run/event-record e)]
        (is (= (update-keys e (comp keyword name)) record))
        (is (string? (contract/write-value contract/Event record)) (pr-str e)))))
  (testing "given an event of another shape → invalid, not a record"
    (doseq [bad [(dissoc f/candidate :event/candidate-hash) (assoc (f/event :execution :running) :tenant "a")]]
      (is (= :invalid-input (:anomaly/type (job-run/event-record bad))) (pr-str bad)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-control-intent-matches-the-decision-and-candidate
  (let [event (f/queue :approve)
        run (f/run-through (:validated f/paths))
        intent {:intent/request {:api-version "1.0" :control-id (:event/control-id event)
                                 :kind :acceptance-decision :payload {:decision :approve}
                                 :expected {:job-revision (:run/revision run) :policy-revision "policy-r1"
                                            :candidate-hash f/digest}}
                :intent/tenant-id (first ids) :intent/principal-id (second ids)
                :intent/policy-revision "policy-r1"}
        queued (assoc event :event/control-intent intent)
        stale (assoc-in queued [:event/control-intent :intent/request :expected :candidate-hash]
                        (apply str (repeat 64 "b")))]
    (is (= (job-run/event-record event) (job-run/event-record queued)))
    (is (= :invalid-input
           (:anomaly/type (job-run/event-record (assoc queued :event/decision :reject)))))
    (is (= intent (get-in (job-run/transition run queued) [:run/controls (:event/control-id event) :intent])))
    (is (= :anomalies.job-run/stale-control-intent (:anomaly/subtype (job-run/transition run stale))))))

(deftest ^{:stratum 1} test-control-intent-is-retained-privately
  (let [control (f/queue :cancel)
        id (:event/control-id control)
        intent {:intent/request {:api-version "1.0" :control-id id :kind :cancel
                                 :expected {:job-revision 0 :policy-revision "policy-r1"}
                                 :payload {:reason "Private fixture text"}}
                :intent/tenant-id (first ids) :intent/principal-id (second ids)
                :intent/policy-revision "policy-r1"}
        queued (assoc control :event/control-intent intent)
        run (job-run/transition (f/run-through []) queued)
        refused (job-run/transition run (f/control :cancel :refused))]
    (is (= intent (get-in refused [:run/controls id :intent])))
    (is (not= (:run/history-hash run) (:run/history-hash (f/run-through [control]))))
    (is (= (job-run/event-record control) (job-run/event-record queued)))
    (is (= (job-run/job (f/run-through [control])) (assoc (job-run/job run)
                                                         :history-hash (:run/history-hash (f/run-through [control])))))
    (doseq [expected [{:job-revision 1} {:job-revision 0 :policy-revision "policy-r0"}
                      {:job-revision 0 :candidate-hash (apply str (repeat 64 "a"))}]]
      (let [event (assoc-in queued [:event/control-intent :intent/request :expected] expected)]
        (is (= :anomalies.job-run/stale-control-intent
               (:anomaly/subtype (job-run/transition (f/run-through []) event))))))
    (is (= :invalid-input
           (:anomaly/type (job-run/event-record (assoc queued :event/control-id (last ids))))))))

(deftest ^{:stratum 1} test-prestart-cancel-is-one-fenced-transition
  (let [request (f/queue :cancel)
        id (:event/control-id request)
        intent {:intent/tenant-id (first ids) :intent/principal-id (second ids)
                :intent/policy-revision "fixture-policy"
                :intent/request {:api-version "1.0" :control-id id :kind :cancel
                                 :payload {} :expected {:job-revision 0}}}
        queued (assoc request :event/control-intent intent)
        apply-cancel (f/control :cancel :applied :event/cancel-before-start? true)
        before (f/run-through [queued])
        applied (job-run/transition before apply-cancel)
        verified (job-run/transition applied (f/control :cancel :verified))]
    (is (= {:state :cancelled :attempt 0} (:execution (job-run/job applied))))
    (is (= (inc (:run/revision before)) (:run/revision applied)))
    (is (= (job-run/next-history-hash (:run/history-hash before) apply-cancel)
           (:run/history-hash applied)))
    (is (= :applied (get-in applied [:run/controls id :state])))
    (is (= :verified (get-in verified [:run/controls id :state])))
    (is (= (job-run/event-record (dissoc apply-cancel :event/cancel-before-start?))
           (job-run/event-record apply-cancel)))
    (doseq [events [[request] [queued (f/event :execution :running)]
                    [queued (f/event :environment :acquiring)]]]
      (is (= :anomalies.job-run/cannot-cancel-before-start
             (:anomaly/subtype (job-run/transition (f/run-through events) apply-cancel)))))))

(deftest ^{:stratum 1} test-projections-are-job-records
  (testing "given an admitted, a published and a cancelled run → each is written as a Job"
    (doseq [events [[] (:published f/paths) [(f/queue :cancel) (f/event :execution :cancelled)]]]
      (is (string? (contract/write-value contract/Job (job-after events))) (pr-str events))))
  (testing "given a run missing a dimension, or the time it entered a state, or a control's queued time → invalid"
    (let [cancel-times [:run/controls (get-in f/controls [:cancel :event/control-id]) :entered-at]
          applied (f/run-through [(f/queue :cancel) (f/event :execution :cancelled) (cancel-at :applied 2)])]
      (doseq [bad [(update (f/run-through []) :run/dimensions dissoc :delivery)
                   (update-in (f/run-through [(f/event :execution :running)])
                              [:run/dimensions :execution :entered-at] dissoc :running)
                   (assoc-in (f/run-through [(f/queue :cancel)]) cancel-times {})
                   (update-in applied cancel-times dissoc :queued)]]
        (is (= :invalid-input (:anomaly/type (job-run/job bad))))))))

(deftest ^{:stratum 1} test-admitted-and-published-jobs
  (testing "given an admitted run → initial states, no timelines, no controls"
    (is (= {:execution {:state :admitted :attempt 0} :domain {:state :none} :cancellation {} :cleanup {}
            :controls [] :pending-approvals [] :revision 0}
           (select-keys (job-after []) [:execution :domain :cancellation :cleanup :controls
                                        :pending-approvals :revision]))))
  (testing "given a published run → its candidate hash, delivery and the approval's control"
    (let [job (job-after (:published f/paths))]
      (is (= [{:state :published :candidate-hash f/digest} {:state :delivered} {:state :completed :attempt 1}]
             [(:domain job) (:delivery job) (:execution job)]))
      (is (= [[:acceptance-decision :queued]] (map (juxt :kind :state) (:controls job)))))))

(deftest ^{:stratum 1} test-cancellation-timeline
  (let [queued (f/queue :cancel :event/at (f/at 1))]
    (testing "given a cancel queued, the run cancelled, the cancel applied and verified → each time kept"
      (let [job (job-after [queued (f/event :execution :cancelled :event/at (f/at 2))
                            (cancel-at :applied 3) (cancel-at :verified 4)])]
        (is (= {:requested-at (f/at 1) :applied-at (f/at 3) :verified-at (f/at 4) :outcome :applied}
               (:cancellation job)))
        (is (= [{:control-id (get-in f/controls [:cancel :event/control-id]) :kind :cancel :state :verified
                 :requested-at (f/at 1) :applied-at (f/at 3) :verified-at (f/at 4)}]
               (:controls job)))))
    (testing "given the only cancel refused → its request, failed"
      (is (= {:requested-at (f/at 1) :outcome :failed}
             (:cancellation (job-after [queued (cancel-at :refused 2)])))))
    (testing "given a cancel still queued and a later one applied → the applied one's times"
      (let [later #uuid "7c9e6679-7425-40de-944b-e07fc1f90ae7"
            events [queued (f/queue :cancel :event/control-id later :event/at (f/at 2))
                    (f/event :execution :cancelled :event/at (f/at 3))
                    (f/event :control :applied :event/control-id later :event/at (f/at 4))]]
        (is (= {:requested-at (f/at 2) :applied-at (f/at 4) :outcome :applied}
               (:cancellation (job-after events))))))))

(deftest ^{:stratum 1} test-controls-in-queue-order
  (let [[a b c] ids]
    (testing "given controls queued at different times and sent out of that order → listed by queue time"
      (is (= [c a b] (map :control-id (:controls (job-after [(queue-at b 3) (queue-at c 1) (queue-at a 2)]))))))
    (testing "given two controls queued at the same time, the higher id sent first → listed by id"
      (is (= [a b] (map :control-id (:controls (job-after [(queue-at b 1) (queue-at a 1)]))))))))

(deftest ^{:stratum 1} test-cancellation-among-cancels
  (let [[a b] ids
        later-sent-first [(queue-at a 2) (queue-at b 1)]]
    (testing "given two cancels still queued, the later one sent first → the first queued"
      (is (= {:requested-at (f/at 1)} (:cancellation (job-after later-sent-first)))))
    (testing "given two cancels both refused, the later one sent first → the last queued, failed"
      (is (= {:requested-at (f/at 2) :outcome :failed}
             (:cancellation (job-after (conj later-sent-first (refuse-at a 3) (refuse-at b 4)))))))))

(deftest ^{:stratum 1} test-cleanup-timeline
  (testing "given a release that went uncertain, then released on retry → first request, released time, applied"
    (let [states [:acquiring :ready :releasing :uncertain :releasing :released]]
      (is (= {:requested-at (f/at 3) :applied-at (f/at 6) :verified-at (f/at 6) :outcome :applied}
             (:cleanup (job-after (map-indexed environment-at states)))))))
  (testing "given an acquisition that failed with nothing made → no cleanup; with an unknown outcome → uncertain"
    (is (= {} (:cleanup (job-after (map-indexed environment-at [:acquiring :released])))))
    (is (= {:outcome :uncertain} (:cleanup (job-after (map-indexed environment-at [:acquiring :uncertain])))))))
