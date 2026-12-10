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
(ns ai.miniforge.workflow.configurable-phase-test
  "The handler and agent-loop phase runners: a missing handler and an agent
   loop that throws each become a failed result, not an exception."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.loop.interface :as loop]
   [ai.miniforge.workflow.configurable-phase :as configurable-phase]
   [ai.miniforge.workflow.configurable-result :as results]
   [ai.miniforge.workflow.messages :as messages]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private loop-failure "agent loop crashed")

(defn- ^{:stratum 0} phase-config
  [phase-id & {:as extra}]
  (merge {:phase/id phase-id
          :phase/name (name phase-id)
          :phase/agent :planner
          :phase/gates []}
         extra))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} throwing-loop
  [& _]
  (throw (ex-info loop-failure {})))

(deftest ^{:stratum 1} test-missing-handler-fails-the-phase
  (testing "given a handler key with no registered handler → a failed result naming it"
    (let [message (messages/t :configurable/missing-phase-handler {:handler-key :etl/absent})
          config (phase-config :acquire :phase/handler :etl/absent)
          result (configurable-phase/execute-handler-phase config {} {:phase-handlers {}})]
      (is (false? (:success? result)))
      (is (= [{:type :missing-phase-handler :message message :phase :acquire :handler :etl/absent}]
             (:errors result)))
      (is (= results/zero-metrics (:metrics result))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-throwing-agent-loop-becomes-a-failed-loop-result
  (testing "given an agent loop that throws → a failed loop result carrying its message"
    (let [message (messages/t :configurable/phase-execution-failed {:error loop-failure})
          execution-context {:llm-backend (agent/create-mock-llm {:content loop-failure})}]
      (with-redefs [loop/run-simple throwing-loop]
        (is (= {:success false :error message :metrics results/zero-metrics}
               (configurable-phase/execute-agent-loop (phase-config :plan) {} execution-context)))))))
