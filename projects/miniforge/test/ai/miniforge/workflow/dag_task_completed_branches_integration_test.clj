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
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.event-stream.sinks.file :as file-sink]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow-resume.interface :as workflow-resume]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-loop :as dag-loop]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [ai.miniforge.workflow.dag-sub-workflow :as sub]
   [ai.miniforge.workflow.dag-task-execution :as task-execution]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.interface.checkpoints :as checkpoints]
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

(deftest ^{:stratum 0 :integration true} test-a-resume-from-a-written-pause-gives-uuid-task-ids
  (testing "given a written :dag/paused event whose completed tasks have
            UUID ids and a checkpoint without completed ids → the resume
            gives those ids as UUIDs"
    (fs/with-temp-dir [dir {:prefix "mf-task-completed-"}]
      (let [stream (es/create-event-stream {:sinks [(file-sink/file-sink {:base-dir (str dir)})]})
            wf-id  (random-uuid)
            a      (random-uuid)]
        (resilience/emit-dag-paused! stream wf-id [a :k] :rate-limit)
        (is (:ok? (es/drain! stream)))
        (is (= #{a :k}
               (:completed-dag-tasks
                (with-redefs [checkpoints/run-checkpoint-root (constantly nil)
                              checkpoints/read-checkpoint-manifest (constantly nil)
                              checkpoints/load-checkpoint-data (fn [& _] {:machine-snapshot {}})]
                  (workflow-resume/reconstruct-context (str dir) (str wf-id))))))))))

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

(deftest ^{:stratum 1 :integration true} test-a-resume-with-uuid-task-ids-forks-from-the-written-branch
  (testing "given a checkpoint whose completed task ids are UUIDs and the
            file events of those tasks → the resume's DAG gives the
            dependent its parent's written branch"
    (fs/with-temp-dir [dir {:prefix "mf-task-completed-"}]
      (let [stream (es/create-event-stream {:sinks [(file-sink/file-sink {:base-dir (str dir)})]})
            wf-id  (random-uuid)
            a      (random-uuid)
            c      (random-uuid)
            seen   (atom nil)]
        (dag-loop/emit-completed-checkpoints!
         [a] {a (task-execution/workflow-result->dag-result
                 a "a" {:success? true :artifact {:artifact/id "a"} :metrics {}
                        :task-branch "task/env-a" :task-commit-sha sha})}
         stream wf-id)
        (is (:ok? (es/drain! stream)))
        (let [reconstructed (with-redefs [checkpoints/run-checkpoint-root (constantly nil)
                                          checkpoints/read-checkpoint-manifest (constantly nil)
                                          checkpoints/load-checkpoint-data
                                          (fn [& _] {:machine-snapshot {:execution/dag-result {:completed-task-ids [a]}}})]
                              (workflow-resume/reconstruct-context (str dir) (str wf-id)))
              run (context/create-context {:workflow/id :resumed :workflow/version "1.0.0"
                                           :workflow/pipeline [{:phase :plan}]}
                                          {:task "Test"}
                                          {:execution-mode :local :branch "main" :repo-path "."
                                           :pre-completed-dag-tasks (:completed-dag-tasks reconstructed)
                                           :pre-completed-dag-branches (:completed-dag-branches reconstructed)})]
          (dag-loop/execute-dag-loop {a {:task/id a :task/description "a" :task/deps []}
                                      c {:task/id c :task/description "c" :task/deps [a]}}
                                     (#'execution-dag/dag-context run) (log/create-logger {:min-level :error})
                                     (fn [task-def ctx]
                                       (reset! seen (sub/task-sub-opts ctx task-def))
                                       (dag/ok {:task-id (:task/id task-def) :status :implemented})))
          (is (= #{a} (:completed-dag-tasks reconstructed)))
          (is (= "task/env-a" (:branch @seen))))))))

(deftest ^{:stratum 1 :integration true} test-a-resume-from-uuid-file-events-alone-skips-the-finished-tasks
  (testing "given file events of finished tasks with UUID ids and a
            checkpoint without completed ids → the resume's DAG runs only
            the dependent, which gets its parent's written branch"
    (fs/with-temp-dir [dir {:prefix "mf-task-completed-"}]
      (let [stream (es/create-event-stream {:sinks [(file-sink/file-sink {:base-dir (str dir)})]})
            wf-id  (random-uuid)
            a      (random-uuid)
            c      (random-uuid)
            ran    (atom [])]
        (dag-loop/emit-completed-checkpoints!
         [a] {a (task-execution/workflow-result->dag-result
                 a "a" {:success? true :artifact {:artifact/id "a"} :metrics {}
                        :task-branch "task/env-a" :task-commit-sha sha})}
         stream wf-id)
        (is (:ok? (es/drain! stream)))
        (let [reconstructed (with-redefs [checkpoints/run-checkpoint-root (constantly nil)
                                          checkpoints/read-checkpoint-manifest (constantly nil)
                                          checkpoints/load-checkpoint-data
                                          (fn [& _] {:machine-snapshot {}})]
                              (workflow-resume/reconstruct-context (str dir) (str wf-id)))
              run (context/create-context {:workflow/id :resumed :workflow/version "1.0.0"
                                           :workflow/pipeline [{:phase :plan}]}
                                          {:task "Test"}
                                          {:execution-mode :local :branch "main" :repo-path "."
                                           :pre-completed-dag-tasks (:completed-dag-tasks reconstructed)
                                           :pre-completed-dag-branches (:completed-dag-branches reconstructed)})]
          (dag-loop/execute-dag-loop {a {:task/id a :task/description "a" :task/deps []}
                                      c {:task/id c :task/description "c" :task/deps [a]}}
                                     (#'execution-dag/dag-context run) (log/create-logger {:min-level :error})
                                     (fn [task-def ctx]
                                       (swap! ran conj [(:task/id task-def) (:branch (sub/task-sub-opts ctx task-def))])
                                       (dag/ok {:task-id (:task/id task-def) :status :implemented})))
          (is (= #{a} (:completed-dag-tasks reconstructed)))
          (is (= [[c "task/env-a"]] @ran)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-task-completed-branches-integration-test))
