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
   test commands run one after the other. The run's deadline ends the
   wait for a slot and bounds the test command (N11 §2.2)."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.logging.interface :as log]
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

(def ^{:stratum 0} ^:private slot-held-ms
  "How far a test moves its clock while it holds the only slot that a
   queued verify waits for: the wait that verify must then log."
  (* 45 1000))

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
  (let [result (verify/with-test-run-slot slots nil run-tests)]
    {:result result
     :interrupted? (.isInterrupted (Thread/currentThread))}))

(defn- ^{:stratum 0} slot-waits
  [log-entries]
  (into []
        (comp (filter #(= :verify/test-slot-waited (:log/event %)))
              (map (juxt :log/level :data)))
        log-entries))

(deftest ^{:stratum 0} the-slot-is-returned-when-the-tests-throw-test
  (testing "given a test command that throws → the exception reaches the
            caller and the slot is free again"
    (let [slots (Semaphore. 1 true)]
      (is (thrown? clojure.lang.ExceptionInfo
                   (verify/with-test-run-slot slots nil #(throw (ex-info "boom" {})))))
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
    (is (= passing-run (verify/with-test-run-slot nil nil (constantly passing-run))))))

(deftest ^{:stratum 1} test-the-test-timeout-is-cut-to-the-time-left
  (testing "given a minute left before the run's deadline → the test
            command's timeout is at most that minute, not the default;
            with no deadline it is the default"
    (let [seen    (atom [])
          timeout (fn [ctx]
                    (with-redefs [verify/run-tests! (fn [_ & {:keys [timeout-ms]}]
                                                      (swap! seen conj timeout-ms)
                                                      passing-run)]
                      (verify/enter-verify ctx))
                    (last @seen))]
      (is (< 50000 (timeout (assoc (verify-ctx nil)
                                   :execution/time-limit {:deadline-ms (+ (System/currentTimeMillis) 60000)}))
             60001))
      (is (= verify/default-test-timeout-ms (timeout (verify-ctx nil)))))))

(deftest ^{:stratum 1} test-the-test-command-gets-the-runs-deadline
  (testing "given a run with a deadline → the test command gets it, so its waits after
            the process exits end by then; with no deadline it gets none"
    (let [deadline (fn [ctx]
                     (let [seen (atom ::none)]
                       (with-redefs [verify/run-tests! (fn [_ & {:keys [deadline-ms]}]
                                                         (reset! seen deadline-ms)
                                                         passing-run)]
                         (verify/enter-verify ctx))
                       @seen))
          deadline-ms (+ (System/currentTimeMillis) 60000)]
      (is (= deadline-ms (deadline (assoc (verify-ctx nil) :execution/time-limit {:deadline-ms deadline-ms}))))
      (is (nil? (deadline (verify-ctx nil)))))))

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
          ran (atom false)
          [logger entries] (log/collecting-logger)
          ctx (assoc (verify-ctx slots :control-state control-state) :execution/logger logger)]
      (.acquire slots)
      (with-redefs [verify/run-tests! (flag-setting-run ran)]
        (let [task (start-thread #(verify/enter-verify ctx))]
          (is (await-queued slots))
          (swap! control-state assoc :stopped true)
          (.release slots)
          (let [result (get-in (deref (:value task) wait-ms nil) [:phase :result])]
            (is (= (messages/t :verify/run-stopped) (get-in result [:metrics :test-output]))))))
      (is (false? @ran))
      (is (empty? (slot-waits @entries)) "a verify that starts no tests logs no wait")
      (is (= 1 (.availablePermits slots))))))

(deftest ^{:stratum 2} one-slot-runs-two-tasks-tests-one-after-the-other-test
  (testing "given one slot and two tasks whose verify overlaps → the second
            task's tests start only after the first task's tests return"
    (let [slots (Semaphore. 1 true)
          first-started (promise)
          finish-first (promise)
          second-started (promise)
          first-task (start-thread #(verify/with-test-run-slot slots nil (blocking-run first-started finish-first)))
          _ (deref first-started wait-ms nil)
          second-task (start-thread #(verify/with-test-run-slot slots nil (recording-run second-started)))]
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

(deftest ^{:stratum 2} test-the-deadline-ends-a-wait-for-a-slot
  (testing "given no free slot and 30 ms left before the run's deadline →
            the wait ends, no tests run, and no permit is added"
    (let [slots  (Semaphore. 0 true)
          ran    (promise)
          task   (start-thread #(verify/with-test-run-slot slots 30 (recording-run ran)))
          result (deref (:value task) wait-ms ::still-waiting)]
      (is (true? (:deadline-passed? result)))
      (is (= (messages/t :verify/deadline-passed-waiting) (:output result)))
      (is (not (realized? ran)))
      (is (= 0 (.availablePermits slots))))))

(deftest ^{:stratum 2} test-verify-after-the-deadline-runs-no-tests
  (testing "given a run whose deadline has passed → verify takes the free
            slot, runs no tests, reports the deadline and frees the slot"
    (let [slots (Semaphore. 1 true)
          ran   (atom false)
          [logger entries] (log/collecting-logger)]
      (with-redefs [verify/run-tests! (flag-setting-run ran)]
        (let [result (get-in (verify/enter-verify (assoc (verify-ctx slots)
                                                         :execution/time-limit {:deadline-ms 1}
                                                         :execution/logger logger))
                             [:phase :result])]
          (is (= (messages/t :verify/deadline-passed) (get-in result [:metrics :test-output])))
          (is (= (messages/t :verify/deadline-passed) (get-in result [:error :message]))
              "the phase's error names the deadline, not a count of failed tests")))
      (is (false? @ran))
      (is (empty? (slot-waits @entries)) "a verify that starts no tests logs no wait")
      (is (= 1 (.availablePermits slots))))))

(deftest ^{:stratum 2} test-verify-whose-slot-wait-meets-the-deadline-reports-it
  (testing "given no free slot and 30 ms left before the run's deadline → verify runs no
            tests, and the phase's error names the deadline that ended the wait"
    (let [slots (Semaphore. 0 true)
          ran   (atom false)]
      (with-redefs [verify/run-tests! (flag-setting-run ran)]
        (let [result (get-in (verify/enter-verify (assoc (verify-ctx slots)
                                                         :execution/time-limit {:deadline-ms (+ (clock/now-ms) 30)}))
                             [:phase :result])]
          (is (= (messages/t :verify/deadline-passed-waiting) (get-in result [:error :message])))))
      (is (false? @ran))
      (is (= 0 (.availablePermits slots))))))

(deftest ^{:stratum 2} test-a-deadline-that-passes-while-the-command-is-inferred-runs-no-tests
  (testing "given a minute left and a command inference that takes two → verify runs no
            tests and reports the deadline; with no deadline the inferred command runs"
    (let [now      (atom (clock/now-ms))
          ran      (atom false)
          seen-cmd (atom nil)
          verify!  (fn [ctx]
                     (with-redefs [clock/now-ms               (fn [] @now)
                                   verify/infer-test-command (fn [_] (swap! now + 120000) "inferred-cmd")
                                   verify/run-tests!         (fn [_ & {:keys [test-cmd]}]
                                                               (reset! seen-cmd test-cmd)
                                                               ((flag-setting-run ran)))]
                       (get-in (verify/enter-verify ctx) [:phase :result])))
          result   (verify! (assoc (verify-ctx nil)
                                   :execution/time-limit {:deadline-ms (+ @now 60000)}))]
      (is (= (messages/t :verify/deadline-passed) (get-in result [:error :message])))
      (is (false? @ran))
      (verify! (verify-ctx nil))
      (is (= [true "inferred-cmd"] [@ran @seen-cmd])))))

(deftest ^{:stratum 2} test-verify-logs-how-long-it-waited-for-a-slot
  (testing "given the clock moving on while verify waits for the only slot → verify logs
            that wait once, at info level, with its task and execution; a run with no
            slots logs none"
    (let [slots (Semaphore. 1 true)
          now (atom (clock/now-ms))
          task-id (random-uuid)
          [logger entries] (log/collecting-logger)
          ctx (-> (verify-ctx slots) (assoc :execution/logger logger) (assoc-in [:execution/input :task/id] task-id))
          logged {:verify/slot-wait-ms slot-held-ms :task/id task-id :execution/id (:execution/id ctx)}]
      (.acquire slots)
      (with-redefs [clock/now-ms (fn [] @now)
                    verify/run-tests! (fn [& _] passing-run)]
        (let [task (start-thread #(verify/enter-verify ctx))]
          (is (await-queued slots))
          (swap! now + slot-held-ms)
          (.release slots)
          (deref (:value task) wait-ms nil))
        (is (= [[:info logged]] (slot-waits @entries)))
        (reset! entries [])
        (verify/enter-verify (assoc (verify-ctx nil) :execution/logger logger))
        (is (empty? (slot-waits @entries)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.verify-test-run-slot-test)
  :leave-this-here)
