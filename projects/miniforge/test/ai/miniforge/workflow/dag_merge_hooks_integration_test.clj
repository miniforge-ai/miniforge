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
(ns ai.miniforge.workflow.dag-merge-hooks-integration-test
  "A merge of parent branches runs no hook that a parent branch carries,
   on real repositories whose core.hooksPath is a path in the checkout."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :as repos :refer [git!]]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private hooks-dir
  "The directory of the checkout that core.hooksPath names."
  ".githooks")

(def ^{:stratum 0} ^:private hook-names
  "Hooks git runs for a worktree add, a merge or a commit even when it is
   given --no-verify."
  ["post-checkout" "post-merge" "prepare-commit-msg" "post-commit"
   "reference-transaction" "post-index-change"])

(def ^{:stratum 0} ^:private shared-file
  "The file both parents change when their merge is to conflict."
  "shared.txt")

(def ^{:stratum 0} ^:private parent-tasks
  "Registry entries for the two parent tasks."
  {:a {:branch "task-a"} :b {:branch "task-b"}})

(defn- ^{:stratum 0} commit-parent!
  "Commit `text` in `file` on a new branch off main, and go back to main."
  [repo branch file text]
  (git! repo "checkout" "-q" "-b" branch "main")
  (spit (str (fs/path repo file)) text)
  (git! repo "add" file)
  (git! repo "commit" "-q" "-m" branch)
  (git! repo "checkout" "-q" "main"))

(defn- ^{:stratum 0} hooks-that-ran
  "The names of the hooks that left a marker."
  [markers]
  (into #{} (map fs/file-name) (fs/list-dir markers)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolve-shared-file!
  "The resolution agent: write both parents' text to the shared file."
  [worktree _conflict _iteration]
  (spit (str (fs/path worktree shared-file)) "from a\nfrom b\n")
  {:edits/applied 1})

(defn- ^{:stratum 1} with-hooked-repo
  "Call `f` with a repository whose main branch carries the hooks and whose
   core.hooksPath names them, and with the directory where each hook that
   runs leaves a marker with its name."
  [f]
  (let [base    (fs/create-temp-dir {:prefix "merge-hooks-"})
        markers (str (fs/create-dirs (fs/path base "markers")))]
    (try
      (let [repo (repos/repo! (fs/path base "repo") {"a.txt" "init\n"})]
        (git! repo "branch" "-M" "main")
        (fs/create-dirs (fs/path repo hooks-dir))
        (doseq [hook hook-names]
          (repos/marker-script! (fs/path repo hooks-dir hook) (str (fs/path markers hook))))
        (git! repo "add" hooks-dir)
        (git! repo "commit" "-q" "-m" "hooks")
        (git! repo "config" "core.hooksPath" hooks-dir)
        (f repo markers))
      (finally (fs/delete-tree base)))))

(defn- ^{:stratum 1} merge-parents!
  "Merge the two parent tasks' branches for a task that depends on both,
   with `edit-fn` as the agent that resolves a conflict."
  [repo edit-fn]
  (dag-merge/merge-parent-branches!
   {:execution/repo-path      repo
    :execution/worktree-path  repo
    :workflow-id              (str (random-uuid))
    :dag/branch-registry      (atom (reduce-kv dag/register-branch
                                               (dag/create-branch-registry) parent-tasks))
    :dag/resolution-overrides {:agent-edit-fn edit-fn}}
   {:task/id "task-c" :task/deps [:a :b]}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-hooks-of-the-checkout-are-live-test
  (testing "given git without the merge's options → a hook of the checkout runs"
    (with-hooked-repo
      (fn [repo markers]
        (process/sh {:dir repo :env (release/local-git-env)}
                    "git" "commit" "--allow-empty" "--no-verify" "-q" "-m" "live")
        (is (contains? (hooks-that-ran markers) "prepare-commit-msg"))))))

(deftest ^{:stratum 2} a-merge-of-parents-runs-no-hook-test
  (doseq [[label file-of-b resolved?] [["parents that merge cleanly" "b.txt" false]
                                       ["parents that conflict" shared-file true]]]
    (testing (str "given " label " → they are merged and no hook runs")
      (with-hooked-repo
        (fn [repo markers]
          (commit-parent! repo "task-a" shared-file "from a\n")
          (commit-parent! repo "task-b" file-of-b "from b\n")
          (let [result (merge-parents! repo resolve-shared-file!)]
            (is (dag/ok? result) (pr-str result))
            (is (= resolved? (boolean (get-in result [:data :resolved?]))))
            (is (= #{} (hooks-that-ran markers)))))))))
