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
(ns ai.miniforge.workflow.dag-merge-config-programs-integration-test
  "A multi-parent merge in a repository whose own config names a program
   git runs, a filter, a merge driver or an include: the merge's git steps
   that can run one do not run, and the merge fails with :merge/reason
   :config-programs. A key the merge's options turn off still merges.
   Real git in a temp repository."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [commit-file! run-git!]]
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
  (let [repo (str (fs/create-temp-dir {:prefix "dag-merge-programs-"}))]
    (try
      (run-git! repo "init" "-q" "-b" "main")
      (run-git! repo "config" "user.email" "test@miniforge.ai")
      (run-git! repo "config" "user.name" "miniforge-test")
      (run-git! repo "config" "commit.gpgsign" "false")
      (commit-file! repo "README.md" "initial\n" "init")
      (binding [*repo* repo] (f))
      (finally (fs/delete-tree repo)))))

(defn ^{:stratum 0} marker
  "The file the test's program creates in REPO when it runs."
  [repo]
  (str (fs/file repo ".git" "program-ran")))

(defn ^{:stratum 0} touch-command
  "A shell command that creates the file at PATH, then copies stdin to
   stdout."
  [path]
  (str "touch '" path "'; cat"))

(defn ^{:stratum 0} attribute!
  "Give every path ATTRIBUTE in REPO's info/attributes, which every
   worktree of it reads and no commit holds."
  [repo attribute]
  (spit (str (fs/file repo ".git" "info" "attributes")) (str "* " attribute "\n")))

(defn ^{:stratum 0} parent-branch!
  "Branch BRANCH off main in REPO with PATH holding CONTENT, then return
   to main."
  [repo branch path content]
  (run-git! repo "checkout" "-q" "-b" branch "main")
  (commit-file! repo path content (str branch " writes " path))
  (run-git! repo "checkout" "-q" "main"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merged
  "The reason, program keys, refs under refs/miniforge/ and whether the
   marker exists after merging parents task-a and task-b in REPO, with
   EXTRA in the DAG context."
  ([repo] (merged repo {}))
  ([repo extra]
   (let [registry (reduce-kv dag/register-branch (dag/create-branch-registry)
                             {:a {:branch "task-a"} :b {:branch "task-b"}})
         result   (dag-orch/merge-parent-branches!
                   (merge {:execution/repo-path     repo
                           :execution/worktree-path repo
                           :workflow-id             (str (random-uuid))
                           :dag/branch-registry     (atom registry)}
                          extra)
                   two-parent-task)]
     {:reason (or (:merge/reason result) (:resolution/reason result))
      :keys   (:merge/program-keys result)
      :refs   (:out (run-git! repo "for-each-ref" "--format=%(refname)" "refs/miniforge/"))
      :ran?   (fs/exists? (marker repo))})))

(deftest ^{:stratum 1} test-an-invalid-parent-name-comes-before-the-config-check
  (testing "given an include in the repository's config and a parent branch named -x → branch-name-invalid, as before any git runs"
    (run-git! *repo* "config" "include.path" (str (fs/file *repo* ".git" "absent.inc")))
    (let [registry (reduce-kv dag/register-branch (dag/create-branch-registry)
                              {:a {:branch "-x"} :b {:branch "task-b"}})]
      (is (= :anomalies/dag-multi-parent-branch-name-invalid
             (:anomaly/category (dag-orch/merge-parent-branches!
                                 {:execution/repo-path *repo* :execution/worktree-path *repo*
                                  :workflow-id (str (random-uuid)) :dag/branch-registry (atom registry)}
                                 two-parent-task)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-clean-filter-defined-during-resolution-stops-its-add
  (testing "given a conflict whose resolution defines a clean filter → the add does not run, the reason is :config-programs, and the filter does not run"
    (parent-branch! *repo* "task-a" "src/conflict.txt" "from a\n")
    (parent-branch! *repo* "task-b" "src/conflict.txt" "from b\n")
    (attribute! *repo* "filter=mark")
    (let [edit (fn [worktree _conflict _iteration]
                 (spit (str worktree "/src/conflict.txt") "from a\nfrom b\n")
                 (run-git! worktree "config" "filter.mark.clean" (touch-command (marker *repo*)))
                 {:edits/applied 1})]
      (is (= {:reason :config-programs :keys ["filter.mark.clean"] :refs "" :ran? false}
             (merged *repo* {:dag/resolution-overrides {:agent-edit-fn edit}}))))))

(deftest ^{:stratum 2} test-a-merge-driver-stops-the-merge
  (testing "given a merge driver defined after both parents changed one file → no merge, reason :config-programs, and the driver does not run"
    (parent-branch! *repo* "task-a" "src/both.txt" "a\n")
    (parent-branch! *repo* "task-b" "src/both.txt" "b\n")
    (attribute! *repo* "merge=mark")
    (run-git! *repo* "config" "merge.mark.driver" (str "touch '" (marker *repo*) "'; cp %B %A"))
    (is (= {:reason :config-programs :keys ["merge.mark.driver"] :refs "" :ran? false}
           (merged *repo*)))))

(deftest ^{:stratum 2} test-an-include-for-the-merge-worktree-stops-its-checkout
  (testing "given an includeIf for linked worktrees that defines a smudge filter → no worktree add, reason :config-programs, and the filter does not run"
    (parent-branch! *repo* "task-a" "src/a.txt" "a\n")
    (parent-branch! *repo* "task-b" "src/b.txt" "b\n")
    (attribute! *repo* "filter=mark")
    (let [included (str (fs/file *repo* ".git" "worktrees.inc"))]
      (run-git! *repo* "config" "--file" included "filter.mark.smudge" (touch-command (marker *repo*)))
      (run-git! *repo* "config" "includeIf.gitdir:**/.git/worktrees/**.path" included))
    (is (= {:reason :config-programs :keys ["includeif.gitdir:**/.git/worktrees/**.path"] :refs "" :ran? false}
           (merged *repo*)))))

(deftest ^{:stratum 2} test-a-hooks-path-the-merge-turns-off-still-merges
  (testing "given core.hooksPath naming a directory of hooks → the merge succeeds and no hook runs"
    (parent-branch! *repo* "task-a" "src/a.txt" "a\n")
    (parent-branch! *repo* "task-b" "src/b.txt" "b\n")
    (let [hooks (fs/file *repo* ".git" "mark-hooks")]
      (fs/create-dirs hooks)
      (doseq [hook ["post-checkout" "post-merge" "pre-commit" "reference-transaction"]]
        (let [f (fs/file hooks hook)]
          (spit (str f) (str "#!/bin/sh\ntouch '" (marker *repo*) "'\n"))
          (fs/set-posix-file-permissions f "rwxr-xr-x")))
      (run-git! *repo* "config" "core.hooksPath" (str hooks)))
    (let [{:keys [reason refs ran?]} (merged *repo*)]
      (is (nil? reason))
      (is (seq refs))
      (is (false? ran?)))))

(use-fixtures :each repo-fixture)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-config-programs-integration-test)
  :leave-this-here)
