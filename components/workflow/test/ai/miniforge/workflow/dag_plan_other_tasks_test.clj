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
(ns ai.miniforge.workflow.dag-plan-other-tasks-test
  (:require
   [ai.miniforge.workflow.dag-plan-other-tasks :as sut]
   [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dag-task [id deps]
  {:task/id id
   :task/deps deps
   :task/description (str "Task " (name id))
   :task/acceptance-criteria [(str (name id) " is done")]
   :task/exclusive-files [(str "src/" (name id) ".clj")]
   :task/type :implement})

(defn- ^{:stratum 0} listed-descriptions [tasks]
  (into {} (map (juxt :task/id #(mapv :task/description (:task/other-plan-tasks %)))) tasks))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} add-other-plan-tasks-test
  (testing "given a chain a <- b <- c → each task lists the tasks it does not depend on, in plan order"
    (is (= {:a ["Task b" "Task c"] :b ["Task c"] :c []}
           (listed-descriptions
            (sut/add-other-plan-tasks [(dag-task :a []) (dag-task :b [:a]) (dag-task :c [:b])])))))
  (testing "given a diamond → the two middle tasks list each other, and the fan-in task lists none"
    (is (= {:a ["Task b" "Task c" "Task d"] :b ["Task c" "Task d"] :c ["Task b" "Task d"] :d []}
           (listed-descriptions
            (sut/add-other-plan-tasks [(dag-task :a []) (dag-task :b [:a])
                                       (dag-task :c [:a]) (dag-task :d [:b :c])])))))
  (testing "given two tasks with no path between them → each lists the other"
    (is (= {:a ["Task b"] :b ["Task a"]}
           (listed-descriptions (sut/add-other-plan-tasks [(dag-task :a []) (dag-task :b [])])))))
  (testing "given a plan of one task → no key, so the task is as it was"
    (let [tasks [(dag-task :a [])]]
      (is (= tasks (sut/add-other-plan-tasks tasks)))))
  (testing "a listed task carries its description, criteria and files only"
    (is (= [{:task/description "Task b"
             :task/acceptance-criteria ["b is done"]
             :task/exclusive-files ["src/b.clj"]}]
           (:task/other-plan-tasks
            (first (sut/add-other-plan-tasks [(dag-task :a []) (dag-task :b [:a])])))))))
