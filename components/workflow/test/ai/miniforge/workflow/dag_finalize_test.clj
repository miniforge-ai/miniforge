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
(ns ai.miniforge.workflow.dag-finalize-test
  "Which tasks a DAG's terminal result lists as failed, with their messages,
   including a failure in a batch whose rate-limited task ran again, and the
   ids of every failed task, a dependent of a failed task included."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-finalize :as dag-finalize]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private tasks-map
  "Task :failed ran and failed; :dependent depends on it and never ran;
   :rate-limited ran, hit a rate limit, and was left undone."
  {:failed       {:task/deps []}
   :dependent    {:task/deps [:failed]}
   :rate-limited {:task/deps []}})

(def ^{:stratum 0} ^:private all-results
  {:failed       (dag/err :task-execution-failed "Exceeded 5 redirects" {})
   :rate-limited (dag/err :task-execution-failed "rate limit reached" {})})

(defn- ^{:stratum 0} plan-task
  ([id] (plan-task id []))
  ([id deps]
   {:task/id           id
    :task/description  "stand-in task"
    :task/type         :implement
    :task/dependencies deps}))

(defn- ^{:stratum 0} run-task
  "Stand-in for `execute-single-task`: FAILING-ID's task fails; LIMITED-ID's
   task hits a rate limit on its first run and succeeds on the next."
  [failing-id limited-id limited-runs task-def _context]
  (let [task-id (:task/id task-def)]
    (cond
      (= failing-id task-id)
      (dag/err :task-execution-failed "Exceeded 5 redirects" {})

      (and (= limited-id task-id) (= 1 (swap! limited-runs inc)))
      (dag/err :task-execution-failed "429 Too Many Requests" {})

      :else
      (dag/ok {:task-id task-id :artifacts []}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finalize
  [all-failed]
  (let [[logger _] (log/collecting-logger)]
    (dag-finalize/finalize-dag tasks-map #{} all-failed all-results [] 1 logger)))

(deftest ^{:stratum 1} test-failure-in-a-rate-limited-batch-is-listed
  (testing "given a batch with a failed task and a rate-limited task that runs again → the failed task is listed"
    (let [[logger _] (log/collecting-logger)
          failing-id (random-uuid)
          limited-id (random-uuid)
          plan {:plan/id (random-uuid)
                :plan/name "failure beside a rate limit"
                :plan/tasks [(plan-task failing-id) (plan-task limited-id)]}]
      (with-redefs [dag-orch/execute-single-task (partial run-task failing-id limited-id (atom 0))
                    resilience/handle-rate-limited-batch (constantly {:action :continue})]
        (let [result (dag-orch/execute-plan-as-dag plan {:logger logger})]
          (is (= 1 (:tasks-completed result)))
          (is (= [{:task-id failing-id :message "Exceeded 5 redirects"}]
                 (:task-failures result))))))))

(deftest ^{:stratum 1} test-failed-task-ids-include-a-failed-task-s-dependents
  (testing "given a task that fails, one that depends on it and one that succeeds →
            :failed-task-ids lists the failed task and its dependent, sorted, and
            :task-failures only the one that ran"
    (let [[logger _] (log/collecting-logger)
          [failing-id dependent-id ok-id] (sort-by str (repeatedly 3 random-uuid))
          plan {:plan/id (random-uuid)
                :plan/name "a failure and its dependent"
                :plan/tasks [(plan-task dependent-id [failing-id]) (plan-task failing-id) (plan-task ok-id)]}]
      (with-redefs [dag-orch/execute-single-task (partial run-task failing-id nil (atom 0))]
        (let [result (dag-orch/execute-plan-as-dag plan {:logger logger})]
          (is (= 1 (:tasks-completed result)))
          (is (= [failing-id dependent-id] (:failed-task-ids result)))
          (is (= [failing-id] (mapv :task-id (:task-failures result)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-task-failures-lists-failed-tasks-that-ran
  (testing "given a failed task, its dependent and a rate-limited task left undone → only the failed task is listed"
    (is (= [{:task-id :failed :message "Exceeded 5 redirects"}]
           (:task-failures (finalize #{:failed :dependent}))))))

(deftest ^{:stratum 2} test-no-failed-task-leaves-no-task-failures
  (testing "given no failed task → the result has no :task-failures or :failed-task-ids"
    (is (not (contains? (finalize #{}) :task-failures)))
    (is (not (contains? (finalize #{}) :failed-task-ids)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-finalize-test))
