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
(ns ai.miniforge.job-run.model-test
  "The bundled model loads with one machine per job-contract dimension. A
   definition off its schema or off the contract's states is a :fault."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.model :as model]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} broken-definitions
  {"a state job-contract does not list" [[:dimensions :delivery :fsm/states :lost] {:type :final}]
   "an event named apart from its target" [[:dimensions :delivery :fsm/states :none :on :pending] :failed]
   "an initial state not declared" [[:dimensions :domain :fsm/initial] :draft]
   "an invariant on an unknown dimension" [[:invariants 0 :if :tenant] #{:none}]
   "a condition state the dimension lacks" [[:invariants 3 :if :domain] #{:acceptd}]
   "an entered state the dimension lacks" [[:invariants 1 :then :entered :execution] #{:runing}]
   "a control state the control machine lacks" [[:invariants 3 :then :control :states] #{:aplied}]
   "a control kind job-contract lacks" [[:invariants 3 :then :control :kind] :acceptance]
   "a decision job-contract lacks" [[:invariants 3 :then :control :decision] :approved]})

(deftest ^{:stratum 0} test-model-loads-on-the-contract-states
  (testing "given the bundled model → it compiles, one machine per job-contract dimension"
    (is (not (anomaly/anomaly? model/model)))
    (is (= (set (keys contract/run-states)) (set (keys (:machines model/model)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-broken-definition-is-a-fault
  (doseq [[label [path value]] broken-definitions]
    (testing (str "given " label " → a :fault anomaly")
      (is (= [:fault :anomalies.job-run/invalid-model]
             ((juxt :anomaly/type anomaly/subtype) (model/compile-model (assoc-in model/definition path value))))))))
