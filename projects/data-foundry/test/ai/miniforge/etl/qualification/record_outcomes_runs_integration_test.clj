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
(ns ai.miniforge.etl.qualification.record-outcomes-runs-integration-test
  "The record outcomes gate's harness runs each fixture through the ETL
   entry point and says what the run did and what the fake service got.
   Together the runs take over half a second, so the test lives in this
   project."
  (:require
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.etl.qualification.record-outcomes-observe :as observe]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private observed
  "Every fixture's run, gathered once for the namespace."
  (delay (observe/observe)))

(def ^{:stratum 0} ^:private run-keys
  "What the harness says of every run."
  #{:success? :status :run-id :exit-code :problems :stage-runs :file :requests :taken})

(def ^{:stratum 0} ^:private taken-once
  "What the service has taken once it has every accepted record once."
  (zipmap fx/accepted (repeat 1)))

(defn- ^{:stratum 0} receipt-problems
  "The problems the stages of `run` name in their sink's receipts."
  [run]
  (set (map :receipt/problem (mapcat :receipt/problems (:stage-runs run)))))

(defn- ^{:stratum 0} errors
  "The errors `run` names: what it was refused for before it read anything,
   and what its stages say of rules that gave no verdict."
  [run]
  (set (concat (:problems run) (mapcat :rule-errors (:stage-runs run)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-every-fixture-has-a-run
  (testing "every fixture → one run under its id, with what the criteria read"
    (let [fixture-ids (map :fixture/id (into fx/deliveries observe/faults))]
      (is (= (set fixture-ids) (set (keys @observed))))
      (is (= #{run-keys} (set (map (comp set keys) (vals @observed))))))))

(deftest ^{:stratum 1} test-a-run-says-what-the-service-got
  (testing "the run that leaves records out → one request with the accepted records, taken but for the failed ones"
    (let [{:keys [requests taken]} (:partial @observed)]
      (is (= [(vec fx/accepted)] requests))
      (is (= (into fx/delivered fx/unknown) (into (sorted-set) (keys taken)))))))

(deftest ^{:stratum 1} test-a-recovery-goes-on-from-the-run-before-it
  (testing "a fixture that recovers → its file names that run, and its requests are only its own"
    (let [{:keys [partial recovery repeatable-recovery]} @observed]
      (is (= (:run-id partial) (get-in recovery [:file :pipeline-run/recovers])))
      (is (= (:run-id recovery) (get-in repeatable-recovery [:file :pipeline-run/recovers])))
      (is (= [(vec fx/failed)] (:requests recovery)))
      (is (= [(vec fx/unknown)] (:requests repeatable-recovery))))))

(deftest ^{:stratum 1} test-recoveries-share-a-service-and-faults-have-their-own
  (testing "the recoveries → the service keeps what the run before them gave it"
    (is (= taken-once (:taken (:recovery @observed)))))
  (testing "a fault that sends nothing → its service has taken nothing"
    (is (= {} (:taken (:complete-with-rejections @observed)))))
  (testing "a fault that sends its records → its service has taken them once, not beside another run's"
    (is (= taken-once (:taken (:duplicate @observed))))))

(deftest ^{:stratum 1} test-a-fault-shows-in-its-run
  (doseq [{:fixture/keys [id expect]} fx/broken-receipts]
    (testing (str "a sink whose receipts are " (name id) " → its run names the problem the fixture expects")
      (is (contains? (receipt-problems (get @observed id)) expect))))
  (doseq [{:fixture/keys [id expect]} fx/broken-validators]
    (testing (str "the fixture " (name id) " → its run names the error the fixture expects")
      (is (contains? (errors (get @observed id)) expect)))))
