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
(ns ai.miniforge.cli.main.commands.plan-executor-test
  "A DAG file's tasks normalize to plan tasks that keep the keys the DAG
   orchestrator schedules and scopes by."
  (:require
   [ai.miniforge.cli.main.commands.plan-executor :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private task-path
  "A file the task alone writes: its prompt's Task Paths, its review scope,
   and the overlap key that keeps it out of a batch with another writer."
  "components/agent/src/ai/miniforge/agent/planner.clj")

(def ^{:stratum 0} ^:private task-component
  "The Polylith component the task's files belong to."
  "agent")

(def ^{:stratum 0} ^:private task-stratum
  "A stratum above the root, so the task's deps can be wired from it."
  1)

(def ^{:stratum 0} ^:private normalized-task-keys
  "The keys every normalized DAG-file task carries, whatever it declares."
  #{:task/id :task/dependencies :task/description
    :task/acceptance-criteria :task/type})

(defn- ^{:stratum 0} dag-task
  "A task as a DAG file (`{:dag-id ... :tasks [...]}`) spells it: a string
   id, a `:task/deps` set, and a bare `:description`."
  [& {:as extra}]
  (merge {:task/id "task-a"
          :task/deps #{}
          :description "Implement the task"}
         extra))

(defn- ^{:stratum 0} normalized-task
  [task]
  (-> {:dag-id "plan-executor-test" :tasks [task]}
      sut/normalize-dag-to-plan
      :plan/tasks
      first))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-dag-task-exclusive-files-reach-plan-task
  (testing "given a DAG-file task with exclusive files → the plan task carries them"
    (let [task (normalized-task (dag-task :task/exclusive-files [task-path]))]
      (is (= [task-path] (:task/exclusive-files task))))))

(deftest ^{:stratum 1} test-dag-task-component-and-stratum-reach-plan-task
  (testing "given a DAG-file task with a component and stratum → the plan task carries both"
    (let [task (normalized-task (dag-task :task/component task-component
                                          :task/stratum task-stratum))]
      (is (= task-component (:task/component task)))
      (is (= task-stratum (:task/stratum task))))))

(deftest ^{:stratum 1} test-dag-task-without-scope-keys-gains-none
  (testing "given a DAG-file task with none of these keys → the plan task adds none"
    (is (= normalized-task-keys
           (set (keys (normalized-task (dag-task))))))))
