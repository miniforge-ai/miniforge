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
(ns ai.miniforge.workflow.dag-task-execution-test
  "Tests for workflow-result->dag-result's error-shape handling: a plain
   string sub-workflow error vs. a v2 multi-parent merge anomaly map
   short-circuited by run-mini-workflow before the sub-workflow runs; and
   a failed task's rate-limit judgement reaching the DAG's batch loop."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-merge-anomaly :as merge-anomaly]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [ai.miniforge.workflow.dag-task-execution :as dag-task-execution]
   [ai.miniforge.workflow.rate-limit-judgment-fixtures :as judgment]))

;------------------------------------------------------------------------------ Layer 0

;; workflow-result->dag-result tests
(deftest ^{:stratum 0} workflow-result->dag-result-string-error-test
  (testing "plain string error (the common sub-workflow-failed path) passes
            through unchanged as dag/err's message"
    (let [wf-result (dag-plan/workflow-failure "Sub-workflow failed" dag-plan/zero-metrics)
          result    (dag-task-execution/workflow-result->dag-result :task-a "desc" wf-result)]
      (is (= "Sub-workflow failed" (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :merge/anomaly))))))

(deftest ^{:stratum 0} workflow-result->dag-result-merge-anomaly-test
  (testing "a v2 multi-parent merge anomaly map (run-mini-workflow's
            short-circuit before the sub-workflow runs) is unpacked to its
            own :anomaly/message for dag/err's message slot — not passed
            through as a raw map, which would make unwrap-anomaly fall back
            to its generic 'Unwrap called on error result' text — while the
            full anomaly stays reachable under :merge/anomaly for
            :anomaly/category-based classification downstream."
    (let [anomaly   (merge-anomaly/branch-unresolvable-anomaly
                     {:task/id :parent-a} {:exit 128 :err "fatal: bad revision"})
          wf-result (dag-plan/workflow-failure anomaly nil)
          result    (dag-task-execution/workflow-result->dag-result :task-c "desc" wf-result)]
      (is (= (:anomaly/message anomaly) (get-in result [:error :message]))
          "message is the anomaly's own text, not the raw map")
      (is (= anomaly (get-in result [:error :data :merge/anomaly]))
          "the full typed anomaly survives for downstream :anomaly/category classification")
      (is (= :anomalies/dag-multi-parent-branch-unresolvable
             (get-in result [:error :data :merge/anomaly :anomaly/category]))))))

(defn- ^{:stratum 0} failed-task-result
  "The DAG result of a task whose sub-workflow failed with PHASE-RESULTS and
   recorded no run error, as `run-mini-workflow` and
   `workflow-result->dag-result` build it."
  [phase-results]
  (let [run {:execution/status :failed
             :execution/errors []
             :execution/phase-results phase-results}
        context {:execution/run-pipeline-fn (fn [_sw _in _opts] run)
                 :execution/workflow {:workflow/pipeline []}
                 :execution/opts {:branch "main"}}
        task-def {:task/id (random-uuid) :task/description "desc" :task/deps []}]
    (dag-task-execution/workflow-result->dag-result
     :task-a "desc" (dag-task-execution/run-mini-workflow task-def context))))

(defn- ^{:stratum 0} run-one-task-plan
  "Run a one-task plan through the DAG, its task ending with RESULT."
  [result]
  (let [[logger _] (log/collecting-logger)
        plan {:plan/id (random-uuid)
              :plan/name "test-plan"
              :plan/tasks [{:task/id (random-uuid)
                            :task/description "Task A"
                            :task/type :implement
                            :task/dependencies []}]}]
    (with-redefs [dag-orch/execute-single-task (fn [_task-def _context] result)]
      (binding [resilience/*sleep!* (fn [_] (throw (ex-info "unexpected sleep" {})))]
        (dag-orch/execute-plan-as-dag plan {:logger logger})))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-failed-task-carries-its-phase-s-rate-limit-judgement-test
  (testing "given verify's error, which verify judged not a rate limit, as the only error → it is carried"
    (let [result (failed-task-result
                  {:verify (judgment/judged-phase judgment/failing-tests-summary false)})]
      (is (= judgment/failing-tests-summary (get-in result [:error :message])))
      (is (false? (get-in result [:error :data :rate-limited?])))))
  (testing "given implement ended on an unfinished check named for rate limits → it is carried"
    (let [result (failed-task-result {:implement judgment/unfinished-check-phase})]
      (is (= judgment/unfinished-check-reason (get-in result [:error :message])))
      (is (false? (get-in result [:error :data :rate-limited?])))))
  (testing "given implement's rate limit beside an error verify judged not one → verify's judgement is not carried"
    (let [result (failed-task-result
                  {:implement (judgment/judged-phase judgment/limit-reply true)
                   :verify (judgment/judged-phase judgment/failing-tests-summary false)})]
      (is (= judgment/limit-reply (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :rate-limited?)))))
  (testing "given verify's error with no judgement against a rate limit → none is carried"
    (let [result (failed-task-result {:verify (judgment/judged-phase judgment/limit-reply nil)})]
      (is (= judgment/limit-reply (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :rate-limited?)))))
  (testing "given implement's error, which implement judged not a rate limit → none is carried"
    (let [result (failed-task-result
                  {:implement (judgment/judged-phase judgment/missed-limit-wording false)})]
      (is (= judgment/missed-limit-wording (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :rate-limited?))))))

(deftest ^{:stratum 1} the-dag-keeps-a-phase-s-rate-limit-judgement-test
  (doseq [[given phase-results]
          [["verify's error" {:verify (judgment/judged-phase judgment/failing-tests-summary false)}]
           ["implement's unfinished check" {:implement judgment/unfinished-check-phase}]]]
    (testing (str "given a task that failed on " given ", which reads as a rate limit → the run fails, not pauses")
      (let [result (run-one-task-plan (failed-task-result phase-results))]
        (is (not (:success? result)))
        (is (not (:paused? result)))
        (is (= 1 (:tasks-failed result))))))
  (testing "given a task that failed on implement's error → the run pauses for the rate limit"
    (let [result (run-one-task-plan
                  (failed-task-result
                   {:implement (judgment/judged-phase judgment/missed-limit-wording false)}))]
      (is (true? (:paused? result))))))
