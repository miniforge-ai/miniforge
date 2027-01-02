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
(ns ai.miniforge.phase-software-factory.task-criteria-test
  "The acceptance criteria in a run's input, and the planner's and the
   reviewer's tasks carrying them; the reviewer's also carries the plan's
   other tasks of a DAG task, and asks for evidence of the spec's."
  (:require
   [ai.miniforge.phase-software-factory.plan-agent :as plan-agent]
   [ai.miniforge.phase-software-factory.review-task :as review-task]
   [ai.miniforge.phase-software-factory.task-criteria :as task-criteria]
   [ai.miniforge.phase.interface :as phase]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private spec-criteria
  ["A new test covers an interrupt that arrives while (f) runs"])

(def ^{:stratum 0} ^:private task-criteria
  ["The flag is read without Boolean/valueOf"])

(defn- ^{:stratum 0} planner-task [input]
  (with-redefs [phase/load-guidance-addendum (constantly nil)]
    (:task (plan-agent/build-planner-task input nil nil))))

(defn- ^{:stratum 0} reviewer-task [input]
  (with-redefs [phase/load-and-filter-behaviors (constantly nil)]
    (:task (review-task/build-review-task
            {:execution/input input
             :execution/phase-results
             {:implement {:artifact {:code/files [{:path "src/a.clj" :content "(ns a)"}]}}}}))))

(deftest ^{:stratum 0} from-input-prefers-the-tasks-own-criteria-test
  (testing "given a DAG task's criteria beside the spec's → the task's, even
            when it has none"
    (is (= ["mine"] (task-criteria/from-input {:task/acceptance-criteria ["mine"]
                                               :acceptance-criteria ["spec's"]})))
    (is (nil? (task-criteria/from-input {:task/acceptance-criteria []
                                         :acceptance-criteria ["spec's"]}))))
  (testing "given a lone string → that string"
    (is (= "one" (task-criteria/from-input {:task/acceptance-criteria "one"}))))
  (testing "given none, empty ones or a scalar → nil"
    (doseq [input [{} {:acceptance-criteria nil} {:acceptance-criteria []}
                   {:task/acceptance-criteria ""} {:task/acceptance-criteria :all}]]
      (is (nil? (task-criteria/from-input input))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} spec-criteria-test
  (testing "given the spec's criteria → true"
    (is (true? (task-criteria/spec-criteria? {:acceptance-criteria spec-criteria}))))
  (testing "given a DAG task's criteria, even none beside the spec's → false"
    (is (false? (task-criteria/spec-criteria? {:task/acceptance-criteria task-criteria})))
    (is (false? (task-criteria/spec-criteria? {:task/acceptance-criteria []
                                               :acceptance-criteria spec-criteria}))))
  (testing "given no criteria → false"
    (is (false? (task-criteria/spec-criteria? {})))))

(def ^{:stratum 1} ^:private inputs
  "Input of a spec's run, of a DAG task's, and of a run with no criteria."
  {:spec {:title "t" :description "d" :acceptance-criteria spec-criteria}
   :task {:title "t" :description "d" :task/acceptance-criteria task-criteria}
   :none {:title "t" :description "d"}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-planner-and-the-reviewer-are-given-the-criteria-test
  (doseq [[agent build] {:planner planner-task :reviewer reviewer-task}]
    (testing (str "given a spec's criteria → the " (name agent) "'s task has them")
      (is (= spec-criteria (:task/acceptance-criteria (build (:spec inputs))))))
    (testing (str "given a DAG task's criteria → the " (name agent) "'s task has them")
      (is (= task-criteria (:task/acceptance-criteria (build (:task inputs))))))
    (testing (str "given no criteria → the " (name agent) "'s task has no such key")
      (is (not (contains? (build (:none inputs)) :task/acceptance-criteria))))))

(deftest ^{:stratum 2} the-reviewer-is-given-the-plan-s-other-tasks-test
  (let [other-tasks [{:task/description "Add the CLI command"}]]
    (testing "given a DAG task's other plan tasks → the reviewer's task has them"
      (is (= other-tasks (:task/other-plan-tasks
                          (reviewer-task (assoc (:task inputs) :task/other-plan-tasks other-tasks))))))
    (testing "given none → the reviewer's task has no such key"
      (is (not (contains? (reviewer-task (:task inputs)) :task/other-plan-tasks))))))

(deftest ^{:stratum 2} only-the-spec-level-reviewer-cites-evidence-test
  (testing "given the spec's criteria → the reviewer's task asks for evidence"
    (is (true? (:task/criteria-evidence? (reviewer-task (:spec inputs))))))
  (testing "given a DAG task's criteria or none → it does not"
    (doseq [input [(:task inputs) (:none inputs)]]
      (is (not (contains? (reviewer-task input) :task/criteria-evidence?))))))
