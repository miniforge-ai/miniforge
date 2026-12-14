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
(ns ai.miniforge.pr-train.merge-operations-test
  "Tests for ready-to-merge, blocking, merge, and fail-merge operations."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.pr-train.interface :as train]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private concurrent-callers
  "Threads that call merge-next at the same moment in the atomicity tests."
  16)

(def ^{:stratum 0} ^:private race-attempts
  "Fresh trains each atomicity test races on; one lost update fails it."
  50)

(defn- ^{:stratum 0} approve-and-pass!
  "Move PR `pr-number` of train `train-id` to approved, with CI passed."
  [mgr train-id pr-number]
  (doseq [status [:open :reviewing :approved]]
    (train/update-pr-status mgr train-id pr-number status))
  (train/update-pr-ci-status mgr train-id pr-number :passed))

(defn- ^{:stratum 0} run-at-once
  "The results of calling each of `thunks` on its own thread, all released
   at the same moment."
  [thunks]
  (let [gate    (promise)
        callers (mapv (fn [thunk] (future @gate (thunk))) thunks)]
    (deliver gate :go)
    (mapv deref callers)))

;; ============================================================================
;; State management tests
;; ============================================================================
(deftest ^{:stratum 0} update-pr-status-test
  (testing "update-pr-status transitions PR state"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/repo" 123 "url" "branch" "PR")

      (let [t1 (train/update-pr-status mgr train-id 123 :open)]
        (is (some? t1))
        (is (= :open (:pr/status (train/get-pr-from-train mgr train-id 123)))))

      (let [t2 (train/update-pr-status mgr train-id 123 :reviewing)]
        (is (some? t2))
        (is (= :reviewing (:pr/status (train/get-pr-from-train mgr train-id 123)))))

      (let [t3 (train/update-pr-status mgr train-id 123 :approved)]
        (is (some? t3))
        (is (= :approved (:pr/status (train/get-pr-from-train mgr train-id 123)))))))

  (testing "invalid transitions return nil"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/repo" 123 "url" "branch" "PR")
      (is (nil? (train/update-pr-status mgr train-id 123 :approved)))
      (is (= :draft (:pr/status (train/get-pr-from-train mgr train-id 123)))))))

(deftest ^{:stratum 0} update-pr-ci-status-test
  (testing "update-pr-ci-status updates CI status"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/repo" 123 "url" "branch" "PR")

      (train/update-pr-ci-status mgr train-id 123 :running)
      (is (= :running (:pr/ci-status (train/get-pr-from-train mgr train-id 123))))

      (train/update-pr-ci-status mgr train-id 123 :passed)
      (is (= :passed (:pr/ci-status (train/get-pr-from-train mgr train-id 123)))))))

;; ============================================================================
;; Ready-to-merge tests
;; ============================================================================
(deftest ^{:stratum 0} ready-to-merge-test
  (testing "PR is ready when deps merged, approved, CI passed, gates passed"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/a" 100 "url1" "branch" "PR 1")
      (train/add-pr mgr train-id "acme/b" 200 "url2" "branch" "PR 2")
      (train/link-prs mgr train-id)

      (is (empty? (train/get-ready-to-merge mgr train-id)))

      (train/update-pr-status mgr train-id 100 :open)
      (train/update-pr-status mgr train-id 100 :reviewing)
      (train/update-pr-status mgr train-id 100 :approved)
      (train/update-pr-ci-status mgr train-id 100 :passed)

      (is (= [100] (train/get-ready-to-merge mgr train-id)))

      (train/update-pr-status mgr train-id 200 :open)
      (train/update-pr-status mgr train-id 200 :reviewing)
      (train/update-pr-status mgr train-id 200 :approved)
      (train/update-pr-ci-status mgr train-id 200 :passed)

      (is (= [100] (train/get-ready-to-merge mgr train-id)))))

  (testing "PR becomes ready after deps merge"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/a" 100 "url1" "branch" "PR 1")
      (train/add-pr mgr train-id "acme/b" 200 "url2" "branch" "PR 2")
      (train/link-prs mgr train-id)

      (train/update-pr-status mgr train-id 100 :open)
      (train/update-pr-status mgr train-id 100 :reviewing)
      (train/update-pr-status mgr train-id 100 :approved)
      (train/update-pr-ci-status mgr train-id 100 :passed)

      (train/update-pr-status mgr train-id 200 :open)
      (train/update-pr-status mgr train-id 200 :reviewing)
      (train/update-pr-status mgr train-id 200 :approved)
      (train/update-pr-ci-status mgr train-id 200 :passed)

      (train/merge-next mgr train-id)
      (train/complete-merge mgr train-id 100)

      (is (= [200] (train/get-ready-to-merge mgr train-id))))))

;; ============================================================================
;; Blocking PR tests
;; ============================================================================
(deftest ^{:stratum 0} get-blocking-test
  (testing "blocking PRs are those that could proceed but aren't ready"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/a" 100 "url1" "branch" "PR 1")
      (train/add-pr mgr train-id "acme/b" 200 "url2" "branch" "PR 2")
      (train/link-prs mgr train-id)

      (train/update-pr-status mgr train-id 100 :open)
      (train/update-pr-ci-status mgr train-id 100 :passed)

      (is (= [100] (train/get-blocking mgr train-id)))

      (train/update-pr-status mgr train-id 200 :open)

      (is (= [100] (train/get-blocking mgr train-id))))))

;; ============================================================================
;; Merge action tests
;; ============================================================================
(deftest ^{:stratum 0} merge-next-test
  (testing "merge-next marks the next ready PR as merging"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/a" 100 "url1" "branch" "PR 1")
      (train/link-prs mgr train-id)

      (is (nil? (train/merge-next mgr train-id)))

      (train/update-pr-status mgr train-id 100 :open)
      (train/update-pr-status mgr train-id 100 :reviewing)
      (train/update-pr-status mgr train-id 100 :approved)
      (train/update-pr-ci-status mgr train-id 100 :passed)

      (let [result (train/merge-next mgr train-id)]
        (is (= 100 (:pr-number result)))
        (is (some? (:train result)))
        (is (= :merging (:pr/status (train/get-pr-from-train mgr train-id 100))))))))

(deftest ^{:stratum 0} complete-merge-test
  (testing "complete-merge marks PR as merged"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/a" 100 "url1" "branch" "PR 1")
      (train/link-prs mgr train-id)

      (train/update-pr-status mgr train-id 100 :open)
      (train/update-pr-status mgr train-id 100 :reviewing)
      (train/update-pr-status mgr train-id 100 :approved)
      (train/update-pr-ci-status mgr train-id 100 :passed)
      (train/merge-next mgr train-id)

      (train/complete-merge mgr train-id 100)
      (is (= :merged (:pr/status (train/get-pr-from-train mgr train-id 100)))))))

(deftest ^{:stratum 0} fail-merge-test
  (testing "fail-merge marks PR as failed and creates rollback plan"
    (let [mgr (train/create-manager)
          train-id (train/create-train mgr "Test" (random-uuid) nil)]
      (train/add-pr mgr train-id "acme/a" 100 "url1" "branch" "PR 1")
      (train/link-prs mgr train-id)

      (train/update-pr-status mgr train-id 100 :open)
      (train/update-pr-status mgr train-id 100 :reviewing)
      (train/update-pr-status mgr train-id 100 :approved)
      (train/update-pr-ci-status mgr train-id 100 :passed)
      (train/merge-next mgr train-id)

      (let [updated (train/fail-merge mgr train-id 100 "Merge conflict")]
        (is (= :failed (:pr/status (train/get-pr-from-train mgr train-id 100))))
        (is (some? (:train/rollback-plan updated)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ready-train
  "[manager train-id] for a train whose PRs `pr-numbers` are all approved
   with CI passed. `linked?` chains them in merge order."
  [pr-numbers linked?]
  (let [mgr      (train/create-manager)
        train-id (train/create-train mgr "Test" (random-uuid) nil)]
    (doseq [n pr-numbers]
      (train/add-pr mgr train-id "acme/a" n (str "url" n) "branch" (str "PR " n)))
    (when linked?
      (train/link-prs mgr train-id))
    (doseq [n pr-numbers]
      (approve-and-pass! mgr train-id n))
    [mgr train-id]))

(defn- ^{:stratum 1} race-merge-next
  "The PR numbers marked when `concurrent-callers` threads call
   `merge-next` with `args` on one train at once."
  [mgr train-id & args]
  (->> (run-at-once (repeat concurrent-callers #(apply train/merge-next mgr train-id args)))
       (keep :pr-number)
       sort))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} merge-next-with-expected-pr-test
  (testing "given the expected PR is not the next ready one → nothing is marked"
    (let [[mgr train-id] (ready-train [100 200] false)]
      (is (nil? (train/merge-next mgr train-id 200)))
      (is (= [100 200] (train/get-ready-to-merge mgr train-id)))))
  (testing "given the expected PR is the next ready one → it is marked merging"
    (let [[mgr train-id] (ready-train [100 200] false)
          result         (train/merge-next mgr train-id 100)]
      (is (= 100 (:pr-number result)))
      (is (= :merging (:pr/status (train/get-pr-from-train mgr train-id 100))))))
  (testing "given a train that does not exist → nothing is marked"
    (is (nil? (train/merge-next (train/create-manager) (random-uuid) 100)))))

(deftest ^{:stratum 2} merge-next-marks-each-pr-once-test
  (testing "given concurrent calls on a linked train → only the first PR is marked, once"
    (dotimes [_ race-attempts]
      (let [[mgr train-id] (ready-train [100 200] true)]
        (is (= [100] (race-merge-next mgr train-id))))))
  (testing "given concurrent calls on independent PRs → each is marked once"
    (dotimes [_ race-attempts]
      (let [[mgr train-id] (ready-train [100 200 300] false)]
        (is (= [100 200 300] (race-merge-next mgr train-id))))))
  (testing "given concurrent calls that all expect the same PR → it is marked once"
    (dotimes [_ race-attempts]
      (let [[mgr train-id] (ready-train [100 200] false)]
        (is (= [100] (race-merge-next mgr train-id 100)))))))

(deftest ^{:stratum 2} concurrent-updates-keep-each-other-test
  (testing "given concurrent CI updates on different PRs → every update is kept"
    (dotimes [_ race-attempts]
      (let [pr-numbers     (range 1 (inc concurrent-callers))
            [mgr train-id] (ready-train [] false)]
        (doseq [n pr-numbers]
          (train/add-pr mgr train-id "acme/a" n (str "url" n) "branch" (str "PR " n)))
        (run-at-once (map (fn [n] #(train/update-pr-ci-status mgr train-id n :passed)) pr-numbers))
        (is (every? #(= :passed (:pr/ci-status (train/get-pr-from-train mgr train-id %)))
                    pr-numbers)))))
  (testing "given merge-next racing CI updates on another PR → the merging mark is kept"
    (dotimes [_ race-attempts]
      (let [[mgr train-id] (ready-train [100 200] false)]
        (run-at-once (cons #(train/merge-next mgr train-id)
                           (repeat (dec concurrent-callers)
                                   #(train/update-pr-ci-status mgr train-id 200 :passed))))
        (is (= :merging (:pr/status (train/get-pr-from-train mgr train-id 100))))))))

(deftest ^{:stratum 2} concurrent-adds-keep-every-pr-test
  (testing "given concurrent add-pr calls → every PR joins, each in its own place"
    (dotimes [_ race-attempts]
      (let [pr-numbers     (range 1 (inc concurrent-callers))
            [mgr train-id] (ready-train [] false)]
        (run-at-once (map (fn [n] #(train/add-pr mgr train-id "acme/a" n (str "url" n) "branch" (str "PR " n)))
                          pr-numbers))
        (let [prs (:train/prs (train/get-train mgr train-id))]
          (is (= (set pr-numbers) (set (map :pr/number prs))))
          (is (= (set pr-numbers) (set (map :pr/merge-order prs)))))))))
