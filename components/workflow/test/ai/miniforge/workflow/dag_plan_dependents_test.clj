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
(ns ai.miniforge.workflow.dag-plan-dependents-test
  (:require
   [ai.miniforge.workflow.dag-plan-dependents :as sut]
   [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dag-task [id deps]
  {:task/id id
   :task/deps deps
   :task/description (str "Task " (name id))
   :task/acceptance-criteria [(str (name id) " is done")]
   :task/exclusive-files [(str "src/" (name id) ".clj")]
   :task/type :implement})

(defn- ^{:stratum 0} dependent-descriptions [tasks]
  (into {} (map (juxt :task/id #(mapv :task/description (:task/dependent-tasks %)))) tasks))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} add-dependent-tasks-test
  (testing "given a chain a <- b <- c → each task gets every task that reaches it, in plan order"
    (is (= {:a ["Task b" "Task c"] :b ["Task c"] :c []}
           (dependent-descriptions
            (sut/add-dependent-tasks [(dag-task :a []) (dag-task :b [:a]) (dag-task :c [:b])])))))
  (testing "given a diamond → the fan-in task is listed once"
    (is (= {:a ["Task b" "Task c" "Task d"] :b ["Task d"] :c ["Task d"] :d []}
           (dependent-descriptions
            (sut/add-dependent-tasks [(dag-task :a []) (dag-task :b [:a])
                                      (dag-task :c [:a]) (dag-task :d [:b :c])])))))
  (testing "given a task nothing depends on → no key, so the task is as it was"
    (let [tasks [(dag-task :a []) (dag-task :b [])]]
      (is (= tasks (sut/add-dependent-tasks tasks)))))
  (testing "a dependent carries its description, criteria and files only"
    (is (= [{:task/description "Task b"
             :task/acceptance-criteria ["b is done"]
             :task/exclusive-files ["src/b.clj"]}]
           (:task/dependent-tasks
            (first (sut/add-dependent-tasks [(dag-task :a []) (dag-task :b [:a])])))))))
