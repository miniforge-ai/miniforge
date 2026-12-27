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
(ns ai.miniforge.workflow.runner-completed-with-warnings-test
  "A run whose last phase completes it with warnings, as a DAG phase does
   when the checkout lacks work an earlier attempt finished
   (`execution-dag/record-combined-unavailable`), run through the whole
   pipeline loop. The loop stops there and the run stays completed, also
   when the run's deadline passes during that phase. Here,
   not in the workflow component, because it runs the loop and its
   checkpoint writes, which take over 100 ms."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.workflow.checkpoint-root-support :as checkpoint-root-support]
   [ai.miniforge.workflow.context :as ctx]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.isolation-support :as isolation]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-environment :as runner-environment]
   [ai.miniforge.workflow.runner-loop :as runner-loop]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} warned-phase
  "A phase that completes and records that the checkout lacks a finished
   task's work, as the DAG phase does."
  :runner-test-completed-with-warnings)

(def ^{:stratum 0} entered
  "How many times `warned-phase` ran."
  (atom 0))

(def ^{:stratum 0} ^:private phase-budget
  "The budget `warned-phase` declares."
  {:tokens 1 :iterations 1 :time-seconds 1})

(def ^{:stratum 0} ^:private no-usage
  "The metrics of a phase that used nothing."
  {:tokens 0 :duration-ms 0})

(def ^{:stratum 0} ^:private max-phases
  "The loop's runaway bound, as the workflow default sets it."
  50)

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the test clock reads until `warned-phase` runs."
  1000000)

(def ^{:stratum 0} ^:private limit-ms
  "The run's time limit: any length, as the clock jumps to its end."
  60000)

(defn- ^{:stratum 0} no-environment [f]
  (with-redefs [runner-environment/acquire-execution-environment! (fn [& _] nil)]
    (f)))

;------------------------------------------------------------------------------ Layer 1

(defmethod ^{:stratum 1} phase/get-phase-interceptor-method warned-phase
  [config]
  {:name   ::warned
   :config (phase/merge-with-defaults config)
   :enter  (fn [context]
             (swap! entered inc)
             (phase/enter-context context warned-phase :workflow-tester []
                                  phase-budget
                                  (System/currentTimeMillis) nil))
   :leave  (fn [context]
             (-> context
                 (execution-dag/record-combined-unavailable {:combined/missing [:task-a]})
                 (assoc-in [:phase :name] warned-phase)
                 (assoc-in [:phase :status] :completed)
                 (assoc-in [:phase :metrics] no-usage)
                 (assoc-in [:phase :result]
                           (phase/success nil "completed with warnings" no-usage))))
   :error  (fn [context _ex] context)})

(deftest ^{:stratum 1} test-a-run-completed-with-warnings-ends-the-loop
  (reset! entered 0)
  (let [workflow {:workflow/id :test :workflow/version "1.0.0"
                  :workflow/pipeline [{:phase warned-phase}]}
        result   (runner-loop/execute-pipeline-loop (runner/build-pipeline workflow)
                                                    (ctx/create-context workflow {:task "Test"} {})
                                                    {} (atom {}) max-phases)]
    (testing "given a last phase that completes the run with warnings → the run
              is completed with warnings, not failed"
      (is (= :completed-with-warnings (:execution/status result))))
    (testing "given that run → its phase ran once: the loop stopped when the run
              completed"
      (is (= 1 @entered)))
    (testing "given that run → its only error is the warning, not a runaway's"
      (is (= [:dag-combined-output-unavailable] (mapv :type (:execution/errors result)))))))

(def ^{:stratum 1} ^:private run-limit
  "A governed run's :execution/time-limit, `limit-ms` from `start-ms`."
  {:time-limit-ms limit-ms :deadline-ms (+ start-ms limit-ms)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-run-completed-with-warnings-at-its-deadline-ends-the-loop
  (reset! entered 0)
  (let [workflow {:workflow/id :test :workflow/version "1.0.0"
                  :workflow/pipeline [{:phase warned-phase}]}
        context  (assoc (ctx/create-context workflow {:task "Test"} {}) :execution/time-limit run-limit)
        result   (with-redefs [clock/now-ms (fn [] (if (pos? @entered) (:deadline-ms run-limit) start-ms))]
                   (runner-loop/execute-pipeline-loop (runner/build-pipeline workflow) context
                                                      {} (atom {}) max-phases))]
    (testing "given a last phase that completes the run with warnings as its
              deadline passes → the run is completed with warnings, not failed"
      (is (= :completed-with-warnings (:execution/status result))))
    (testing "given that run → its phase ran once"
      (is (= 1 @entered)))
    (testing "given that run → its only error is the warning: no timeout, and
              no runaway or retry bound"
      (is (= [:dag-combined-output-unavailable] (mapv :type (:execution/errors result)))))))

(phase/register-phase-defaults! warned-phase {:phase warned-phase :agent :workflow-tester :gates []
                                              :budget phase-budget})

(use-fixtures :each
  no-environment
  checkpoint-root-support/with-temp-checkpoint-root)

(use-fixtures :once isolation/with-isolated-host)

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.runner-completed-with-warnings-test))
