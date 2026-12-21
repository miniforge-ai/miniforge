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
(ns ai.miniforge.etl.qualification.admitted-plan-fresh-jvm-integration-test
  "The admitted-plan gate's plan, run in a new JVM that gets only its JSON.
   Starting that JVM takes seconds, so the test lives in this project."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-runs :as runs]
   [ai.miniforge.etl.qualification.files :as files]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private current-pid
  (.pid (java.lang.ProcessHandle/current)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-plan-survives-a-fresh-jvm
  (let [admitted (plan/admit fx/request nil)
        local    (files/with-temp-dir #(runs/run-through-local-api admitted %))
        report   (files/with-temp-dir #(runs/run-in-fresh-jvm (plan/encode admitted) %))
        fresh    (get-in report [:backend :run])]
    (testing "the process → another one, which ended normally"
      (is (nil? (:failed report)))
      (is (int? (:pid report)))
      (is (not= current-pid (:pid report))))
    (testing "the plan → decoded unchanged, and the request admitted there gets the same identity"
      (is (= admitted (:decoded report)))
      (is (= admitted (:readmitted report))))
    (testing "the run → the same ids, graph, outcomes, records and file as in this process"
      (is (= (dissoc local :credentials) (dissoc fresh :credentials))))
    (testing "the credential → resolved only in the process that has it"
      (is (= :unresolved (get-in local [:credentials "issues"])))
      (is (= :resolved (get-in fresh [:credentials "issues"]))))))
