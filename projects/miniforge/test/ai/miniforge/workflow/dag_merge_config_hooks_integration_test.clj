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
(ns ai.miniforge.workflow.dag-merge-config-hooks-integration-test
  "A multi-parent merge in a repository whose config defines a hook: the
   merge's git steps that can run one do not run, and the merge fails
   with :merge/reason :config-hooks. Real git in a temp repository."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [commit-file! define-hook! run-git!]]
   [ai.miniforge.workflow.messages :as messages]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:dynamic *repo* nil)

(def ^{:stratum 0} two-parent-task
  "A task over parents :a and :b."
  {:task/id "task-c" :task/deps [:a :b]})

(defn ^{:stratum 0} repo-fixture
  "Run F with *repo* bound to a fresh repo on main holding README.md."
  [f]
  (let [repo (str (fs/create-temp-dir {:prefix "dag-merge-hooks-"}))]
    (try
      (run-git! repo "init" "-q" "-b" "main")
      (run-git! repo "config" "user.email" "test@miniforge.ai")
      (run-git! repo "config" "user.name" "miniforge-test")
      (run-git! repo "config" "commit.gpgsign" "false")
      (commit-file! repo "README.md" "initial\n" "init")
      (binding [*repo* repo] (f))
      (finally (fs/delete-tree repo)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} marker
  "The file the test hook creates when it runs."
  []
  (str (fs/file *repo* ".git" "hook-ran")))

(defn ^{:stratum 1} parent-branch!
  "Branch BRANCH off main with PATH holding CONTENT, then return to main."
  [branch path content]
  (run-git! *repo* "checkout" "-q" "-b" branch "main")
  (commit-file! *repo* path content (str branch " writes " path))
  (run-git! *repo* "checkout" "-q" "main"))

(defn ^{:stratum 1} merge-context
  "A DAG context over *repo* whose registry holds parents :a and :b on
   branches task-a and task-b, with EXTRA merged in."
  [extra]
  (merge {:execution/repo-path     *repo*
          :execution/worktree-path *repo*
          :workflow-id             (str (random-uuid))
          :dag/branch-registry     (atom (reduce-kv dag/register-branch (dag/create-branch-registry)
                                                    {:a {:branch "task-a"} :b {:branch "task-b"}}))}
         extra))

(defn ^{:stratum 1} merge-refs
  "The refs under refs/miniforge/ in *repo*."
  []
  (:out (run-git! *repo* "for-each-ref" "--format=%(refname)" "refs/miniforge/")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-hook-the-config-defines-stops-the-merge
  (testing "given two parents and a hook the repository's config defines → merge-failed naming its keys, no merge-base ref, and the hook does not run"
    (parent-branch! "task-a" "src/a.txt" "a\n")
    (parent-branch! "task-b" "src/b.txt" "b\n")
    (define-hook! *repo* (marker))
    (let [result (dag-orch/merge-parent-branches! (merge-context {}) two-parent-task)]
      (is (= {:anomaly/category :anomalies/dag-multi-parent-merge-failed
              :merge/reason     :config-hooks
              :merge/hook-keys  ["hook.mark.command" "hook.mark.event"]}
             (select-keys result [:anomaly/category :merge/reason :merge/hook-keys])))
      (is (= "" (merge-refs)))
      (is (not (fs/exists? (marker)))))))

(deftest ^{:stratum 2} test-a-hook-defined-during-resolution-stops-its-commit
  (testing "given a conflict whose resolution also defines a hook → the resolution is not committed, the reason is :config-hooks with the refusal's message and keys, and the hook does not run"
    (parent-branch! "task-a" "src/conflict.txt" "from a\n")
    (parent-branch! "task-b" "src/conflict.txt" "from b\n")
    (let [edit   (fn [worktree _conflict _iteration]
                   (spit (str worktree "/src/conflict.txt") "from a\nfrom b\n")
                   (run-git! worktree "add" "src/conflict.txt")
                   (define-hook! worktree (marker))
                   {:edits/applied 1})
          result (dag-orch/merge-parent-branches!
                  (merge-context {:dag/resolution-overrides {:agent-edit-fn edit}})
                  two-parent-task)]
      (is (= [:anomalies/dag-multi-parent-unresolvable :config-hooks]
             [(:anomaly/category result) (:resolution/reason result)]))
      (is (= ["hook.mark.command" "hook.mark.event"] (:merge/hook-keys result)))
      (is (= (messages/t :dag.merge/config-hooks {:step "add" :keys "hook.mark.command, hook.mark.event"})
             (:anomaly/message result)))
      (is (= "" (merge-refs)))
      (is (not (fs/exists? (marker)))))))

(use-fixtures :each repo-fixture)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-config-hooks-integration-test)
  :leave-this-here)
