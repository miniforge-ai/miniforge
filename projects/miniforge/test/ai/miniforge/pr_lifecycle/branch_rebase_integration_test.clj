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
(ns ai.miniforge.pr-lifecycle.branch-rebase-integration-test
  "A stale pull request's rebase pushes origin's commits of the branch,
   replayed on its base, and no commit that only the worktree holds.
   Project tests: they build repositories and run git against them."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! marker-script! pushed-repo!]]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} base-branch
  "The branch the pull request merges into: not main, which a rebase must
   not assume."
  "develop")

(defn- ^{:stratum 0} add-file!
  "Commit a new file `path` in `worktree` and return the commit."
  [worktree path]
  (spit (str (fs/path worktree path)) path)
  (git! worktree "add" path)
  (git! worktree "commit" "-q" "-m" path)
  (git! worktree "rev-parse" "HEAD"))

(defn- ^{:stratum 0} on-origin
  "The commit `ref` names on origin."
  [{:keys [remote]} ref]
  (git! remote "rev-parse" (str "refs/heads/" ref)))

(defn- ^{:stratum 0} standing
  "What a refused or failed rebase must leave alone: the branch HEAD is on,
   its commit, whether a rebase is under way, and origin's branch."
  [{:keys [worktree remote]}]
  {:on       (git! worktree "rev-parse" "--symbolic-full-name" "HEAD")
   :head     (git! worktree "rev-parse" "HEAD")
   :rebasing (fs/exists? (fs/path worktree ".git" "rebase-merge"))
   :origin   (git! remote "rev-parse" branch)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rebase!
  "Rebase the pull request of `repo`."
  [{:keys [worktree]}]
  (pr-lifecycle/rebase-pr! worktree branch base-branch))

(defn- ^{:stratum 1} with-stale-repo
  "Call `f` with a `pushed-repo!` whose branch has a commit of its own,
   pushed, and whose base has moved on origin by a commit that writes
   `base-file`. The repositories are deleted afterwards."
  [base-file f]
  (let [{:keys [base worktree] :as repo} (pushed-repo! "branch-rebase-")]
    (try
      (git! worktree "checkout" "-q" "-b" base-branch)
      (spit (str (fs/path worktree base-file)) "base\n")
      (git! worktree "add" base-file)
      (git! worktree "commit" "-q" "-m" "base moves")
      (git! worktree "push" "-q" "origin" base-branch)
      (git! worktree "checkout" "-q" branch)
      (git! worktree "branch" "-q" "-D" base-branch)
      (commit-text! worktree "feature\n")
      (git! worktree "push" "-q" "origin" branch)
      (f repo)
      (finally (fs/delete-tree base)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-stale-branch-is-replayed-on-its-base-and-pushed-test
  (with-stale-repo "b.txt"
    (fn [{:keys [worktree] :as repo}]
      (let [{:keys [ok? data]} (rebase! repo)
            {:keys [on head rebasing origin] :as rebased} (standing repo)]
        (testing "given a branch behind its base, checked out at origin's tip → origin has its commit on the base's tip, and so has the local branch"
          (is ok?)
          (is (= {:rebased? true :new-sha head} data))
          (is (= head origin))
          (is (= (on-origin repo base-branch) (git! worktree "rev-parse" "HEAD^")))
          (is (= "feature" (git! worktree "show" "HEAD:a.txt")))
          (is (= [(str "refs/heads/" branch) false] [on rebasing])))
        (testing "given a branch rebased already → it can be rebased again, and nothing changes"
          (is (dag/ok? (rebase! repo)))
          (is (= rebased (standing repo))))))))

(deftest ^{:stratum 2} commits-only-the-worktree-holds-are-not-pushed-test
  (doseq [[given arrange!] {"a commit on the branch that origin does not have" #(add-file! % "unread.txt")
                            "another branch checked out" #(git! % "checkout" "-q" "-b" "other")
                            "HEAD detached at origin's tip" #(git! % "checkout" "-q" "--detach")
                            "a branch behind origin's" #(git! % "reset" "-q" "--hard" "HEAD^")}]
    (testing (str "given " given " → the rebase is refused, and the worktree and origin stay as they were")
      (with-stale-repo "b.txt"
        (fn [{:keys [worktree] :as repo}]
          (arrange! worktree)
          (let [before (standing repo)]
            (is (= :branch-not-at-origin (get-in (rebase! repo) [:error :code])))
            (is (= before (standing repo)))))))))

(deftest ^{:stratum 2} only-origins-commits-are-replayed-test
  (testing "given an unread commit that a branch named like origin's tip and a replace ref for that tip lead to → it does not reach origin"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree remote] :as repo}]
        (let [tip (on-origin repo branch)]
          (git! worktree "checkout" "-q" "--detach")
          (let [unread (add-file! worktree "unread.txt")]
            (git! worktree "checkout" "-q" branch)
            (git! worktree "update-ref" (str "refs/heads/" tip) unread)
            (git! worktree "replace" tip unread)))
        (is (dag/ok? (rebase! repo)))
        (is (= ["a.txt" "b.txt"] (str/split-lines (git! remote "ls-tree" "--name-only" branch))))))))

(deftest ^{:stratum 2} a-replay-that-conflicts-is-taken-back-test
  (testing "given a base that changed the same line → an error, the worktree back on the branch with no rebase under way, and origin as it was"
    (with-stale-repo "a.txt"
      (fn [repo]
        (let [before (standing repo)]
          (is (= :rebase-failed (get-in (rebase! repo) [:error :code])))
          (is (= before (standing repo))))))))

(deftest ^{:stratum 2} a-push-that-failed-can-be-tried-again-test
  (testing "given an origin that refuses the push → the local branch has not moved; once origin takes it, the same call succeeds"
    (with-stale-repo "b.txt"
      (fn [{:keys [remote] :as repo}]
        (let [before (standing repo)]
          (git! remote "config" "receive.denyNonFastForwards" "true")
          (is (= :push-failed (get-in (rebase! repo) [:error :code])))
          (is (= before (standing repo)))
          (git! remote "config" "receive.denyNonFastForwards" "false")
          (is (dag/ok? (rebase! repo))))))))

(deftest ^{:stratum 2} no-other-branch-moves-test
  (testing "given a config that has a rebase move the branches in its range, and another branch at the same commit → that branch stays"
    (with-stale-repo "b.txt"
      (fn [{:keys [worktree] :as repo}]
        (git! worktree "config" "rebase.updateRefs" "true")
        (git! worktree "branch" "stacked")
        (let [before (git! worktree "rev-parse" "stacked")]
          (is (dag/ok? (rebase! repo)))
          (is (= before (git! worktree "rev-parse" "stacked"))))))))

(deftest ^{:stratum 2} no-hook-of-the-checkout-runs-test
  (testing "given a script for every hook a fetch, rebase, checkout or push runs → none runs"
    (with-stale-repo "b.txt"
      (fn [{:keys [base worktree] :as repo}]
        (let [marker (str (fs/path base "hook-ran"))]
          (doseq [hook ["pre-rebase" "post-checkout" "post-commit" "post-rewrite" "pre-push" "reference-transaction"]]
            (marker-script! (fs/path worktree ".git" "hooks" hook) marker))
          (is (dag/ok? (rebase! repo)))
          (is (not (fs/exists? marker))))))))
