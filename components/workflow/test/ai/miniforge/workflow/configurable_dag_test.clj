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
(ns ai.miniforge.workflow.configurable-dag-test
  "A configurable workflow's plan-to-DAG hand-off: when a plan runs as a
   DAG, what the DAG orchestrator receives, and how its result folds back
   into the run context."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.workflow.configurable-dag :as configurable-dag]
   [ai.miniforge.workflow.configurable-result :as results]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.definition :as definition]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private plan-then-done
  {:workflow/id :configurable-dag
   :workflow/version "1.0.0"
   :workflow/phases [{:phase/id :plan :phase/agent :none :phase/next [{:target :done}]}
                     {:phase/id :done :phase/agent :none :phase/next []}]
   :workflow/entry-phase :plan})

(def ^{:stratum 0} ^:private backend (agent/create-mock-llm {:content "unused"}))

(def ^{:stratum 0} ^:private dag-metrics
  {:total-tokens 7 :total-cost 0.5 :total-duration 30})

(defn- ^{:stratum 0} plan-task
  [description]
  {:task/id (random-uuid)
   :task/description description
   :task/type :implement
   :task/dependencies []})

(defn- ^{:stratum 0} plan-phase-result
  "A plan phase's successful result, as a phase handler returns it."
  [plan]
  {:success? true
   :artifacts [plan]
   :errors []
   :metrics dag-orch/zero-metrics})

(defn- ^{:stratum 0} pr-info
  [task-id]
  {:pr-number 7
   :pr-url "https://github.com/example-org/repo/pull/7"
   :branch "task-branch"
   :commit-sha "abc123"
   :task-id task-id
   :deps #{}})

(defn- ^{:stratum 0} recorder
  [calls tag]
  (fn [& args] (swap! calls conj (into [tag] args))))

(defn- ^{:stratum 0} completing-dag
  [seen task-id task-result dag-result]
  (fn [_plan dag-context]
    (reset! seen dag-context)
    ((:on-task-start dag-context) task-id)
    ((:on-task-complete dag-context) task-id task-result)
    dag-result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} two-task-plan
  []
  {:plan/id (random-uuid)
   :plan/name "two independent tasks"
   :plan/tasks [(plan-task "left") (plan-task "right")]})

(defn- ^{:stratum 1} run-context
  "The context `run-configurable-workflow` builds from OPTS."
  [opts]
  (context/create-context (definition/execution-workflow plan-then-done) {:task "dag hand-off"} opts))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-plan-runs-as-dag-only-when-parallelization-is-on
  (let [plan (two-task-plan)
        result (plan-phase-result plan)]
    (testing "given a plan phase with a parallelizable plan → the plan"
      (is (= plan (configurable-dag/should-parallelize-plan? :plan result {}))))
    (testing "given :disable-dag-parallelization → nil"
      (is (nil? (configurable-dag/should-parallelize-plan?
                 :plan result {:disable-dag-parallelization true}))))
    (testing "given another phase → nil"
      (is (nil? (configurable-dag/should-parallelize-plan? :implement result {}))))
    (testing "given an :llm-backend and no :execution/run-pipeline-fn → nil"
      (is (nil? (configurable-dag/should-parallelize-plan? :plan result {:llm-backend backend}))))
    (testing "given an :llm-backend and an :execution/run-pipeline-fn → the plan"
      (is (= plan (configurable-dag/should-parallelize-plan?
                   :plan result {:llm-backend backend :execution/run-pipeline-fn (constantly {})}))))))

(deftest ^{:stratum 2} test-agent-plan-artifact-runs-as-dag
  (testing "given an agent plan phase's result → the plan its :plan artifact holds"
    (let [plan (two-task-plan)
          loop-result {:success true :artifact plan :metrics dag-orch/zero-metrics}
          result (results/build-successful-phase-result loop-result {:phase/id :plan})]
      (is (= plan (configurable-dag/should-parallelize-plan? :plan result {}))))))

(deftest ^{:stratum 2} test-dag-tasks-run-through-the-callers-pipeline
  (testing "given an :llm-backend and an :execution/run-pipeline-fn → each DAG task's sub-workflow runs through it"
    (let [runs (atom #{})
          run-pipeline (fn [workflow _input _opts] (swap! runs conj (:workflow/id workflow)) {})
          opts {:llm-backend backend :execution/run-pipeline-fn run-pipeline}
          plan (two-task-plan)]
      (configurable-dag/execute-dag-for-plan (run-context opts) plan opts {})
      (is (= (set (map #(keyword (str "dag-task-" (:task/id %))) (:plan/tasks plan)))
             @runs)))))

(deftest ^{:stratum 2} test-dag-tasks-reach-the-phase-callbacks
  (let [seen (atom nil)
        calls (atom [])
        task-id (random-uuid)
        task-result {:success? true}
        opts {:pre-completed-dag-tasks #{task-id}}
        ctx (run-context opts)
        callbacks {:on-phase-start (recorder calls :start)
                   :on-phase-complete (recorder calls :complete)}
        task-phase {:phase/id :dag-task :task-id task-id}
        dag (completing-dag seen task-id task-result (dag-plan/dag-execution-result 2 0 [] dag-metrics))]
    (with-redefs [dag-orch/execute-plan-as-dag dag]
      (configurable-dag/execute-dag-for-plan ctx (two-task-plan) opts callbacks))
    (testing "given a run context → the DAG files its events under the run id"
      (is (= (:execution/id ctx) (:workflow-id @seen))))
    (testing "given pre-completed tasks in the run options → the DAG skips them"
      (is (= #{task-id} (:pre-completed-ids @seen))))
    (testing "given a task that starts and completes → each phase callback sees a :dag-task phase"
      (is (= [[:start ctx task-phase] [:complete ctx task-phase task-result]] @calls)))))

(deftest ^{:stratum 2} test-dag-result-folds-into-the-run-context
  (let [pre-completed {:artifact/id (random-uuid)}
        produced {:artifact/id (random-uuid)}
        pr-infos [(pr-info (random-uuid))]
        dag-result (assoc (dag-plan/dag-execution-result 2 0 [produced] dag-metrics) :pr-infos pr-infos)
        opts {:pre-completed-artifacts [pre-completed]}
        ctx (with-redefs [dag-orch/execute-plan-as-dag (constantly dag-result)]
              (configurable-dag/execute-dag-for-plan (run-context opts) (two-task-plan) opts {}))]
    (testing "given pre-completed artifacts → they come before the DAG's own"
      (is (= [pre-completed produced] (:execution/artifacts ctx))))
    (testing "given a DAG result → the context keeps it and its PR infos"
      (is (= dag-result (:execution/dag-result ctx)))
      (is (= dag-result (get-in ctx [:execution/phase-results :dag-execution])))
      (is (= pr-infos (:execution/dag-pr-infos ctx))))
    (testing "given DAG metrics → they add to the run's metrics"
      (is (= (:total-tokens dag-metrics) (get-in ctx [:execution/metrics :tokens]))))))
