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
(ns ai.miniforge.workflow.runner-dag-context-test
  "What the runner's DAG path hands the orchestrator: the run's id, under
   which each task event is filed for workflow-resume and per-run event
   readers, and the task ids a resume restored. And the error a failed DAG
   leaves on the run."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-id (random-uuid))

(def ^{:stratum 0} ^:private passing-id (random-uuid))

(def ^{:stratum 0} ^:private failing-id (random-uuid))

(def ^{:stratum 0} ^:private cap-failure-message
  "The failure a task reports when its sub-workflow stops at the redirect
   cap."
  "Exceeded 5 redirects")

(def ^{:stratum 0} ^:private workflow
  {:workflow/id :runner-dag-context
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase :plan} {:phase :implement}]})

(def ^{:stratum 0} ^:private task-event-types
  #{:dag/task-completed :dag/task-failed})

(defn- ^{:stratum 0} plan-task
  [id]
  {:task/id           id
   :task/description  "stand-in task"
   :task/type         :implement
   :task/dependencies []})

(defn- ^{:stratum 0} dag-failure
  [ctx]
  (->> (:execution/errors ctx)
       (filter (comp #{:dag-execution-failed} :type))
       first))

(def ^{:stratum 0} ^:private iteration-cap-result
  "A failed DAG result that lists no failed task: the loop stopped at its
   iteration cap."
  (dag-plan/dag-execution-error 0 0 "Max iterations exceeded"))

(defn- ^{:stratum 0} run-task
  "Stand-in for `execute-single-task`: FAILING-TASK-ID's task fails with
   FAILURE-MESSAGE; any other task succeeds."
  [failing-task-id failure-message task-def _context]
  (let [task-id (:task/id task-def)]
    (if (= failing-task-id task-id)
      (dag/err :task-execution-failed failure-message {:task-id task-id})
      (dag/ok {:task-id task-id :artifacts [] :metrics dag-plan/zero-metrics}))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private plan-phase-result
  {:name :plan
   :result {:status :success
            :output {:plan/id (random-uuid)
                     :plan/name "two independent tasks"
                     :plan/tasks [(plan-task passing-id) (plan-task failing-id)]}}})

(defn- ^{:stratum 1} run-context
  [stream opts]
  (let [[logger _] (log/collecting-logger)
        run-opts (assoc opts :workflow-id run-id :event-stream stream)]
    (assoc (context/create-context workflow {} run-opts) :logger logger)))

(defn- ^{:stratum 1} run-plan!
  "Run PHASE-RESULT's plan through the runner's DAG path from CTX, with
   `run-task` in place of each task's sub-workflow."
  [ctx phase-result]
  (with-redefs [dag-orch/execute-single-task (partial run-task failing-id cap-failure-message)]
    (execution-dag/try-dag-execution ctx :plan phase-result
                                     (:workflow/pipeline workflow)
                                     context/transition-to-completed
                                     context/transition-to-failed)))

(defn- ^{:stratum 1} published-task-events
  [stream]
  (filter (comp task-event-types :event/type) (es/get-events stream)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-dag-task-events-carry-the-run-id
  (testing "given a run context with its id at :execution/id → each task event carries it as :workflow/id"
    (let [stream (es/create-event-stream {:sinks []})
          _ (run-plan! (run-context stream {}) plan-phase-result)
          task-events (published-task-events stream)]
      (is (= {passing-id :dag/task-completed failing-id :dag/task-failed}
             (into {} (map (juxt :dag/task-id :event/type)) task-events)))
      (is (= #{run-id} (set (map :workflow/id task-events)))))))

(deftest ^{:stratum 2} test-dag-skips-the-tasks-a-resume-restored
  (testing "given a resume that restored the passing task → only the other task runs"
    (let [stream (es/create-event-stream {:sinks []})
          resume-opts {:pre-completed-dag-tasks #{passing-id}}
          _ (run-plan! (run-context stream resume-opts) plan-phase-result)]
      (is (= [failing-id] (map :dag/task-id (published-task-events stream)))))))

(deftest ^{:stratum 2} test-failed-dag-error-names-the-failed-task
  (testing "given one task failing at the redirect cap → the run's error names that task and its message"
    (let [stream (es/create-event-stream {:sinks []})
          message (:message (dag-failure (run-plan! (run-context stream {}) plan-phase-result)))]
      (is (str/includes? message (str failing-id)))
      (is (str/includes? message cap-failure-message))
      (is (not (str/includes? message (str passing-id)))))))

(deftest ^{:stratum 2} test-dag-error-without-failed-tasks-keeps-the-result
  (testing "given a DAG result that lists no failed task → the run's error has no :message and keeps the result"
    (with-redefs [dag-orch/execute-plan-as-dag (constantly iteration-cap-result)]
      (let [stream (es/create-event-stream {:sinks []})
            failure (dag-failure (run-plan! (run-context stream {}) plan-phase-result))]
        (is (not (contains? failure :message)))
        (is (= iteration-cap-result (:dag-result failure)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.runner-dag-context-test))
