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
(ns ai.miniforge.workflow.dag-finalize-test
  "Which tasks a DAG's terminal result lists as failed, with their messages."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-finalize :as dag-finalize]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private tasks-map
  "Task :failed ran and failed; :dependent depends on it and never ran;
   :rate-limited ran, hit a rate limit, and was left undone."
  {:failed       {:task/deps #{}}
   :dependent    {:task/deps #{:failed}}
   :rate-limited {:task/deps #{}}})

(def ^{:stratum 0} ^:private all-results
  {:failed       (dag/err :task-execution-failed "Exceeded 5 redirects" {})
   :rate-limited (dag/err :task-execution-failed "rate limit reached" {})})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finalize
  [all-failed]
  (let [[logger _] (log/collecting-logger)]
    (dag-finalize/finalize-dag tasks-map #{} all-failed all-results [] 1 logger)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-task-failures-lists-failed-tasks-that-ran
  (testing "given a failed task, its dependent and a rate-limited task left undone → only the failed task is listed"
    (is (= [{:task-id :failed :message "Exceeded 5 redirects"}]
           (:task-failures (finalize #{:failed :dependent}))))))

(deftest ^{:stratum 2} test-no-failed-task-leaves-no-task-failures
  (testing "given no failed task → the result has no :task-failures"
    (is (not (contains? (finalize #{}) :task-failures)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-finalize-test))
