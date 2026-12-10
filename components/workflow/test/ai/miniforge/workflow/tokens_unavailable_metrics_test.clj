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
(ns ai.miniforge.workflow.tokens-unavailable-metrics-test
  "LLM usage that was not reported marks the workflow's metrics
   :tokens-unavailable? (and :cost-unavailable?), through phase merges,
   DAG roll-ups and a real pipeline run, so a summed :tokens of 0 is not
   read as a measured zero (#2378)."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.isolation-test-support :as isolation]
   [ai.miniforge.workflow.runner :as runner]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} start {:tokens 0 :cost-usd 0.0 :duration-ms 0})

(def ^{:stratum 0} probe-budget {:tokens 1 :iterations 1 :time-seconds 1})

(deftest ^{:stratum 0} pipeline-run-reports-unreported-usage-test
  (testing "a run whose phase's LLM call reported no usage ends with the mark"
    (let [result (runner/run-pipeline {:workflow/id :usage-unreported
                                       :workflow/version "1.0.0"
                                       :workflow/pipeline [{:phase :usage-unreported-probe}]}
                                      {:task "probe"})]
      (is (= :completed (:execution/status result)))
      (is (zero? (get-in result [:execution/metrics :tokens])))
      (is (true? (get-in result [:execution/metrics :tokens-unavailable?])))
      (is (true? (get-in result [:execution/metrics :cost-unavailable?]))))))

;------------------------------------------------------------------------------ Layer 1

(defmethod ^{:stratum 1} phase/get-phase-interceptor-method :usage-unreported-probe
  [config]
  {:name ::usage-unreported-probe
   :config (phase/merge-with-defaults config)
   :enter #(phase/enter-context % :usage-unreported-probe :workflow-tester []
                                probe-budget (System/currentTimeMillis) nil)
   ;; A phase whose agent's LLM call ran but reported no usage (a Codex
   ;; turn cut before it completed).
   :leave #(-> %
               (assoc-in [:phase :status] :completed)
               (assoc-in [:phase :metrics] {:tokens 0 :duration-ms 5 :usage-unavailable? true})
               (assoc-in [:phase :result] (phase/success nil "ok" {:tokens 0})))
   :error (fn [ctx _ex] ctx)})

(deftest ^{:stratum 1} merge-metrics-marks-unreported-usage-test
  (testing "a phase with unreported usage leaves tokens and cost incomplete"
    (let [merged (context/merge-metrics start {:tokens 0 :duration-ms 5
                                               :usage-unavailable? true})]
      (is (true? (:tokens-unavailable? merged)))
      (is (true? (:cost-unavailable? merged)))
      (is (zero? (:tokens merged)))))
  (testing "a later fully reported phase does not clear the mark"
    (let [merged (-> start
                     (context/merge-metrics {:tokens 0 :duration-ms 5 :usage-unavailable? true})
                     (context/merge-metrics {:tokens 100 :cost-usd 0.01 :duration-ms 5}))]
      (is (true? (:tokens-unavailable? merged)))
      (is (= 100 (:tokens merged)))))
  (testing "a cost the backend reported stays exact when the tokens are unknown"
    (let [merged (context/merge-metrics start {:tokens 0 :cost-usd 0.42 :duration-ms 5
                                               :usage-unavailable? true})]
      (is (true? (:tokens-unavailable? merged)))
      (is (not (contains? merged :cost-unavailable?)))
      (is (= 0.42 (:cost-usd merged)))))
  (testing "a rolled-up run that carries the mark passes it on"
    (is (true? (:tokens-unavailable? (context/merge-metrics
                                      start {:tokens 10 :cost-usd 0.5
                                             :tokens-unavailable? true})))))
  (testing "reported usage, and a phase that spent nothing, leave no mark"
    (is (not (contains? (context/merge-metrics start {:tokens 100 :cost-usd 0.01})
                        :tokens-unavailable?)))
    (is (not (contains? (context/merge-metrics start {:tokens 0 :duration-ms 9})
                        :tokens-unavailable?)))))

(deftest ^{:stratum 1} dag-roll-up-carries-the-mark-test
  (testing "one task with unreported usage marks the DAG result and the parent run"
    (let [agg (dag-orch/aggregate-results
               {:t1 (dag/ok {:metrics {:tokens 100 :cost-usd 0.01 :duration-ms 1}})
                :t2 (dag/err :task-execution-failed "cancelled"
                             {:metrics {:tokens 0 :cost-usd 0.0 :duration-ms 1
                                        :tokens-unavailable? true}})})
          dag-result (dag-plan/dag-execution-result 1 1 [] agg)
          rolled (#'execution-dag/roll-dag-metrics-into-execution
                  {:execution/metrics start} dag-result)]
      (is (true? (:tokens-unavailable? agg)))
      (is (true? (get-in dag-result [:metrics :tokens-unavailable?])))
      (is (true? (get-in rolled [:execution/metrics :tokens-unavailable?])))
      (is (= 100 (get-in rolled [:execution/metrics :tokens])))))
  (testing "fully reported tasks leave no mark"
    (let [agg (dag-orch/aggregate-results
               {:t1 (dag/ok {:metrics {:tokens 100 :cost-usd 0.01 :duration-ms 1}})})]
      (is (not (contains? agg :tokens-unavailable?)))
      (is (not (contains? (:metrics (dag-plan/dag-execution-result 1 0 [] agg))
                          :tokens-unavailable?))))))

(phase/register-phase-defaults! :usage-unreported-probe
                                {:phase :usage-unreported-probe :agent :workflow-tester
                                 :gates [] :budget probe-budget})

(use-fixtures :once isolation/with-isolated-host)
