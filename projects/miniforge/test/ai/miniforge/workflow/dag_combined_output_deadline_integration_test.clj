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
(ns ai.miniforge.workflow.dag-combined-output-deadline-integration-test
  "A finished DAG's combined output merges its leaves' branches and lands
   in the run's checkout by the run's deadline (N11 §2.2):
   `dag-combined-output/combine!` and `execution-dag/apply-dag-success`
   bind it for their git steps. Here, not in the workflow component: each
   case merges real branches in a temp repo."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.context :as ctx]
   [ai.miniforge.workflow.dag-combined-output :as combined]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [run-git! commit-file!]]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.phase-test-support :as phase-test-support]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:dynamic *repo* nil)

(def ^{:stratum 0} tasks
  "Two independent tasks, both leaves, so their branches really merge."
  {:b {:task/id :b}
   :c {:task/id :c}})

(def ^{:stratum 0} branches {:b "task-b" :c "task-c"})

(def ^{:stratum 0} hour-ms (* 60 60 1000))

(def ^{:stratum 0} workflow
  {:workflow/id       :test
   :workflow/version  "1.0.0"
   :workflow/pipeline [{:phase phase-test-support/runner-test-plan}
                       {:phase phase-test-support/runner-test-done}]})

(defn ^{:stratum 0} repo-fixture
  "Run F with *repo* bound to a fresh repo on main, with branches task-b
   and task-c that each add one file."
  [f]
  (let [repo (str (fs/create-temp-dir {:prefix "dag-combined-deadline-"}))]
    (try
      (run-git! repo "init" "-q" "-b" "main")
      (run-git! repo "config" "user.email" "test@miniforge.ai")
      (run-git! repo "config" "user.name" "miniforge-test")
      (run-git! repo "config" "commit.gpgsign" "false")
      (commit-file! repo "README.md" "initial\n" "init")
      (doseq [[path branch] [["src/b.txt" "task-b"] ["src/c.txt" "task-c"]]]
        (run-git! repo "checkout" "-q" "-b" branch "main")
        (commit-file! repo path (str branch "\n") (str branch " writes " path))
        (run-git! repo "checkout" "-q" "main"))
      (binding [*repo* repo] (f))
      (finally (fs/delete-tree repo)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repo-file
  "PATH's content in *repo*'s checkout, or nil when it does not exist."
  [path]
  (let [f (fs/file *repo* path)]
    (when (fs/exists? f) (slurp f))))

(defn ^{:stratum 1} combined-output
  "The combined output a finished DAG over *repo* gets, for a run whose
   deadline is DEADLINE-MS."
  [deadline-ms]
  (let [context {:execution/repo-path     *repo*
                 :execution/worktree-path *repo*
                 :execution/time-limit    {:time-limit-ms hour-ms :deadline-ms deadline-ms}
                 :workflow-id             (str (random-uuid))
                 :dag/combine-output?     true
                 :dag/branch-registry     (atom (reduce-kv (fn [registry id branch]
                                                             (dag/register-branch registry id {:branch branch}))
                                                           (dag/create-branch-registry)
                                                           branches))}]
    (:combined-output (combined/with-combined-output {:success? true} context tasks (set (keys tasks))))))

(defn ^{:stratum 1} land
  "apply-dag-success with OUTPUT, on a run whose checkout is *repo* and
   whose deadline is DEADLINE-MS."
  [output deadline-ms]
  (execution-dag/apply-dag-success
   (assoc (ctx/create-context workflow {:task "Test"} {})
          :execution/worktree-path *repo*
          :execution/time-limit {:time-limit-ms hour-ms :deadline-ms deadline-ms})
   {:success? true :artifacts [] :combined-output output}
   nil
   ctx/transition-to-completed
   ctx/transition-to-failed))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-combined-output-merges-and-lands-before-the-deadline
  (testing "given a deadline an hour away → the leaves merge and their changes land in the checkout"
    (let [deadline (+ (System/currentTimeMillis) hour-ms)
          output   (combined-output deadline)
          result   (land output deadline)]
      (is (= :ready (:combined/status output)))
      (is (not= :failed (:execution/status result)))
      (is (= "task-b\n" (repo-file "src/b.txt")))
      (is (= "task-c\n" (repo-file "src/c.txt"))))))

(deftest ^{:stratum 2} test-a-passed-deadline-stops-the-combined-merge-and-its-landing
  (testing "given a run whose deadline has passed → the merge's git steps do not run"
    (let [output (combined-output (dec (System/currentTimeMillis)))]
      (is (not= :ready (:combined/status output)))
      (is (str/includes? (pr-str output) (messages/t :dag.merge/git-deadline-passed)))))
  (testing "given a merged output and a run whose deadline has passed → nothing lands and the run fails"
    (let [output (combined-output (+ (System/currentTimeMillis) hour-ms))
          result (land output (dec (System/currentTimeMillis)))]
      (is (= :ready (:combined/status output)))
      (is (= :failed (:execution/status result)))
      (is (nil? (repo-file "src/b.txt")))
      (is (nil? (repo-file "src/c.txt"))))))

(use-fixtures :each repo-fixture)

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-combined-output-deadline-integration-test))
