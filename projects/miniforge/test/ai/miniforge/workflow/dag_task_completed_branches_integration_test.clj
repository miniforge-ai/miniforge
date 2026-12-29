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
(ns ai.miniforge.workflow.dag-task-completed-branches-integration-test
  "The `:dag/task-completed` events a DAG writes, read back from the file
   sink's files, give `mf resume` each task's branch-registry entry."
  (:require
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.event-stream.sinks.file :as file-sink]
   [ai.miniforge.workflow-resume.interface :as workflow-resume]
   [ai.miniforge.workflow.dag-loop :as dag-loop]
   [ai.miniforge.workflow.dag-task-execution :as task-execution]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} sha (apply str (repeat 40 "a")))

(defn- ^{:stratum 0} success
  "A task's DAG result as `workflow-result->dag-result` builds it from a
   sub-workflow's success with the keys EXTRA."
  [task-id extra]
  (task-execution/workflow-result->dag-result
   task-id (name task-id) (merge {:success? true :artifact {:artifact/id (name task-id)} :metrics {}} extra)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-written-task-events-give-their-branch-entries
  (testing "given a DAG's completed tasks written by the file sink and read
            back → :a's branch, PR branch and commit, and {} for :n, which
            persisted no branch"
    (fs/with-temp-dir [dir {:prefix "mf-task-completed-"}]
      (let [stream  (es/create-event-stream {:sinks [(file-sink/file-sink {:base-dir (str dir)})]})
            wf-id   (random-uuid)
            results {:a (success :a {:task-branch "task/env-a" :task-commit-sha sha
                                     :pr-info {:branch "mf/a" :pr-number 7}})
                     :n (success :n {})}]
        (dag-loop/emit-completed-checkpoints! [:a :n] results stream wf-id)
        (is (:ok? (es/drain! stream)))
        (is (= {:a {:branch "task/env-a" :pr-branch "mf/a" :commit-sha sha} :n {}}
               (workflow-resume/extract-completed-dag-branches
                (es/read-workflow-events-by-id (str dir) wf-id))))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-task-completed-branches-integration-test))
