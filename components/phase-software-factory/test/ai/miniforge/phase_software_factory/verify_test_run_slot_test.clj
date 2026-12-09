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
(ns ai.miniforge.phase-software-factory.verify-test-run-slot-test
  "A DAG run's tasks share one set of test-run slots, and each task's
   verify runs its test command holding one, so with one slot two tasks'
   test commands run one after the other."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.verify :as verify]
   [ai.miniforge.phase-software-factory.verify-test :as verify-test])
  (:import (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private wait-ms
  "How long a test waits for another thread to reach a point: far longer
   than a thread takes to start under load."
  10000)

(def ^{:stratum 0} ^:private passing-run
  "A test run's result with one passing test."
  {:passed? true :test-count 1 :fail-count 0 :error-count 0})

(defn- ^{:stratum 0} start-thread
  "Call F on a new daemon thread: {:thread t :value promise-of-F's-value}."
  [f]
  (let [value (promise)
        thread (Thread. ^Runnable #(deliver value (f)))]
    (.setDaemon thread true)
    (.start thread)
    {:thread thread :value value}))

(defn- ^{:stratum 0} verify-ctx
  [slots & {:as opts}]
  (assoc (verify-test/create-base-context)
         :execution/opts (assoc opts :dag/test-run-slots slots)
         :phase-config {:phase :verify}))

(defn- ^{:stratum 0} slot-outcome
  "`with-test-run-slot`'s result, and the thread's interrupt flag after it."
  [slots run-tests]
  (let [result (verify/with-test-run-slot slots run-tests)]
    {:result result
     :interrupted? (.isInterrupted (Thread/currentThread))}))

(deftest ^{:stratum 0} the-slot-is-returned-when-the-tests-throw-test
  (testing "given a test command that throws → the exception reaches the
            caller and the slot is free again"
    (let [slots (Semaphore. 1 true)]
      (is (thrown? clojure.lang.ExceptionInfo
                   (verify/with-test-run-slot slots #(throw (ex-info "boom" {})))))
      (is (= 1 (.availablePermits slots))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} await-queued
  "True once a thread waits for a permit; false if none does in `wait-ms`."
  [^Semaphore slots]
  (let [deadline (+ (System/currentTimeMillis) wait-ms)]
    (loop []
      (cond
        (.hasQueuedThreads slots) true
        (> (System/currentTimeMillis) deadline) false
        :else (do (Thread/onSpinWait) (recur))))))

(defn- ^{:stratum 1} recording-run
  [started]
  (fn []
    (deliver started true)
    passing-run))

(defn- ^{:stratum 1} blocking-run
  "Delivers STARTED, then waits up to `wait-ms` for FINISH before passing."
  [started finish]
  (fn []
    (deliver started true)
    (deref finish wait-ms nil)
    passing-run))

(defn- ^{:stratum 1} flag-setting-run
  [ran]
  (fn [& _]
    (reset! ran true)
    passing-run))

(defn- ^{:stratum 1} permit-recording-run
  "A `run-tests!` stand-in that records SLOTS' free permits in FREE."
  [^Semaphore slots free]
  (fn [& _]
    (reset! free (.availablePermits slots))
    passing-run))

(deftest ^{:stratum 1} without-slots-the-tests-run-directly-test
  (testing "given no slots (a run with no DAG) → the test command runs and
            its result is returned"
    (is (= passing-run (verify/with-test-run-slot nil (constantly passing-run))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} enter-verify-runs-the-tests-holding-a-slot-test
  (testing "given the run's slots in :execution/opts → enter-verify's test
            run holds one, and frees it when the run returns"
    (let [slots (Semaphore. 1 true)
          free-during-run (atom nil)]
      (with-redefs [verify/run-tests! (permit-recording-run slots free-during-run)]
        (verify/enter-verify (verify-ctx slots)))
      (is (= 0 @free-during-run))
      (is (= 1 (.availablePermits slots))))))

(deftest ^{:stratum 2} a-cancel-while-waiting-runs-no-tests-test
  (testing "given a task's verify waiting for the slot when the run is
            cancelled → once the slot frees, it runs no tests, reports the
            cancel and frees the slot"
    (let [slots (Semaphore. 1 true)
          control-state (atom {:stopped false})
          ran (atom false)]
      (.acquire slots)
      (with-redefs [verify/run-tests! (flag-setting-run ran)]
        (let [task (start-thread #(verify/enter-verify
                                   (verify-ctx slots :control-state control-state)))]
          (is (await-queued slots))
          (swap! control-state assoc :stopped true)
          (.release slots)
          (let [result (get-in (deref (:value task) wait-ms nil) [:phase :result])]
            (is (= (messages/t :verify/run-stopped) (get-in result [:metrics :test-output]))))))
      (is (false? @ran))
      (is (= 1 (.availablePermits slots))))))

(deftest ^{:stratum 2} one-slot-runs-two-tasks-tests-one-after-the-other-test
  (testing "given one slot and two tasks whose verify overlaps → the second
            task's tests start only after the first task's tests return"
    (let [slots (Semaphore. 1 true)
          first-started (promise)
          finish-first (promise)
          second-started (promise)
          first-task (start-thread #(verify/with-test-run-slot slots (blocking-run first-started finish-first)))
          _ (deref first-started wait-ms nil)
          second-task (start-thread #(verify/with-test-run-slot slots (recording-run second-started)))]
      (is (await-queued slots) "the second task waits for the slot")
      (is (not (realized? second-started)) "its tests have not started")
      (deliver finish-first true)
      (is (= passing-run (deref (:value first-task) wait-ms nil)))
      (is (= passing-run (deref (:value second-task) wait-ms nil)))
      (is (realized? second-started))
      (is (= 1 (.availablePermits slots)) "both tasks freed the slot"))))

(deftest ^{:stratum 2} an-interrupted-wait-runs-no-tests-test
  (testing "given no free slot and an interrupt while waiting → no tests run,
            the result is an interrupted failure, the interrupt flag stays
            set, and no permit is added"
    (let [slots (Semaphore. 0 true)
          ran (promise)
          task (start-thread #(slot-outcome slots (recording-run ran)))]
      (is (await-queued slots))
      (.interrupt ^Thread (:thread task))
      (let [{:keys [result interrupted?]} (deref (:value task) wait-ms nil)]
        (is (false? (:passed? result)))
        (is (true? (:interrupted? result)))
        (is (true? interrupted?)))
      (is (not (realized? ran)))
      (is (= 0 (.availablePermits slots))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.verify-test-run-slot-test)
  :leave-this-here)
