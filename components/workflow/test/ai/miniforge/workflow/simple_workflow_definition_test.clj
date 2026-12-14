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
(ns ai.miniforge.workflow.simple-workflow-definition-test
  "The :simple workflow counts a run as passed only after its tests pass."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.workflow.dag-sub-workflow :as dag-sub-workflow]
   [ai.miniforge.workflow.execution-transition :as transition]
   [ai.miniforge.workflow.fsm :as fsm]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private simple-workflow-resources
  "Both copies of the :simple workflow. The loader reads the versioned file
   when a run names version 2.0.0 and the unversioned one otherwise."
  ["workflows/simple.edn" "workflows/simple-v2.0.0.edn"])

(defn- ^{:stratum 0} read-workflow
  [resource-path]
  (edn/read-string (slurp (io/resource resource-path))))

(defn- ^{:stratum 0} phase-ids
  [workflow]
  (mapv :phase (:workflow/pipeline workflow)))

(defn- ^{:stratum 0} verify-entry
  [workflow]
  (some #(when (= :verify (:phase %)) %) (:workflow/pipeline workflow)))

(defn- ^{:stratum 0} phase-after
  "The phase the workflow's machine is in after the given phase results,
   each turned into an event the way a run's step turns it."
  [workflow results]
  (let [machine (fsm/compile-execution-machine workflow)
        start   (fsm/start-execution machine (fsm/initialize-execution machine))
        step    (fn [state result]
                  (fsm/transition-execution machine state
                                            (transition/determine-phase-event {} result)))]
    (fsm/current-phase-id machine (reduce step start results))))

;------------------------------------------------------------------------------ Layer 1

;; Tests
(deftest ^{:stratum 1} test-simple-workflow-verifies-before-done
  (doseq [resource-path simple-workflow-resources]
    (testing (str "given " resource-path " → verify runs after implement and before done")
      (let [workflow (read-workflow resource-path)]
        (is (= [:plan :implement :verify :done] (phase-ids workflow)))
        (is (= :implement (:on-fail (verify-entry workflow)))
            "A failed verify returns to implement with the failures.")
        (is (not (contains? (verify-entry workflow) :gates))
            "Verify keeps the registry's gate list, which includes tests-pass.")))))

(deftest ^{:stratum 1} test-simple-implement-repairs-a-denial
  (doseq [resource-path simple-workflow-resources]
    (testing (str "given " resource-path " and a gate-denied implement → implement runs again")
      (is (= :implement (phase-after (read-workflow resource-path)
                                     [{:status :completed}
                                      {:status :failed}]))
          "The next implement attempt gets the denial in its prompt."))))

(deftest ^{:stratum 1} test-simple-dag-task-runs-verify
  (testing "given a DAG task under :simple → the task's sub-workflow runs verify"
    (let [context  {:execution/workflow (read-workflow (first simple-workflow-resources))}
          task-def {:task/id "task-a" :task/description "Add a predicate"}]
      (is (= [:implement :verify :done]
             (phase-ids (dag-sub-workflow/task-sub-workflow task-def context)))))))

(deftest ^{:stratum 1} test-simple-already-done-claim-is-verified
  (doseq [resource-path simple-workflow-resources]
    (let [workflow (read-workflow resource-path)]
      (testing (str "given " resource-path " and a plan that reports the work done → implement runs next")
        (is (= :implement (phase-after workflow [{:status :already-satisfied}]))))
      (testing (str "given " resource-path " and an implement that reports the work done → verify runs next")
        (is (= :verify (phase-after workflow [{:status :completed}
                                              {:status :already-implemented}])))))))
