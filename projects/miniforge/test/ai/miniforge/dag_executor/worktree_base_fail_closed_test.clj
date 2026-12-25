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
(ns ai.miniforge.dag-executor.worktree-base-fail-closed-test
  "A task worktree's base, run with real git. A base only origin has is
   used at origin's sha, with no local branch made for it. A worktree that
   cannot be made on its branch at its base fails in a local run, naming
   the base, the remotes when none is origin, or the task branch's locked
   ref; a governed run's placeholder falls back to a detached HEAD and
   records it. A base whose name is a path in the repo or reads as an
   option resolves only as a commit. A failed task-branch attempt leaves
   no branch, directory or worktree entry. Here, not in the dag-executor
   component, because it runs real git and takes over 100 ms."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.worktree.provision :as provision]
   [ai.miniforge.git-repo-fixtures :as fixtures :refer [git!]]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} provisioned
  "`create-worktree` of task-demo at BRANCH in a fresh repository whose
   host HEAD is one commit past its first, with OPTS; SETUP! gets the
   repository first. Returns {:result :repo :host-head :path}."
  [root branch opts setup!]
  (let [repo (fixtures/repo! (fs/path root "repo") {"a.txt" "a"})
        _    (fixtures/commit-text! repo "host only")
        base (str (fs/path root "worktrees"))]
    (setup! repo)
    {:result    (provision/create-worktree base repo "task-demo" branch opts)
     :repo      repo
     :host-head (git! repo "rev-parse" "HEAD")
     :path      (str (fs/path base "task-demo"))}))

(defn- ^{:stratum 0} clone-with-remote-only!
  "A clone, at ROOT/clone, of ROOT/upstream, which holds FILES and whose
   BRANCH (develop when not given) is one commit past its first branch.
   The clone's remote for the upstream is named REMOTE-NAME, and BRANCH is
   only on that remote. Returns {:clone :develop-sha}, the sha BRANCH's."
  ([root remote-name] (clone-with-remote-only! root remote-name "develop" {"a.txt" "a"}))
  ([root remote-name branch files]
   (let [upstream (fixtures/repo! (fs/path root "upstream") files)
         _        (git! upstream "checkout" "-q" "-b" branch)
         sha      (fixtures/commit-text! upstream (str branch " only"))
         _        (git! upstream "checkout" "-q" "-")
         clone    (str (fs/path root "clone"))]
     (git! root "clone" "-q" "-o" remote-name upstream clone)
     {:clone clone :develop-sha sha})))

(defn- ^{:stratum 0} lock-task-ref!
  "Leave the lock a git killed while creating task-demo's branch would."
  [repo]
  (fs/create-dirs (fs/path repo ".git" "refs" "heads"))
  (spit (str (fs/path repo ".git" "refs" "heads" "task-demo.lock")) ""))

(defn- ^{:stratum 0} failing-hook!
  "A post-checkout hook in REPO that exits 1; with BRANCH-ONLY?, only for
   a checkout of a branch, so a detached checkout passes."
  [repo branch-only?]
  (let [hook (fs/path repo ".git" "hooks" "post-checkout")]
    (fs/create-dirs (fs/parent hook))
    (spit (str hook) (if branch-only?
                       "#!/bin/sh\ngit symbolic-ref -q HEAD >/dev/null && exit 1\nexit 0\n"
                       "#!/bin/sh\nexit 1\n"))
    (fs/set-posix-file-permissions hook "rwx------")))

(defn- ^{:stratum 0} unwritable-branch!
  "A branch named unwritable in REPO, one commit past its HEAD, holding a
   file whose 300-byte name is longer than file systems allow, so a
   checkout of it fails after git has made the task branch."
  [repo]
  (let [blob (git! repo "rev-parse" "HEAD:a.txt")]
    (git! repo "update-index" "--add" "--cacheinfo" (str "100644," blob "," (apply str (repeat 300 "x"))))
    (git! repo "commit" "-q" "-m" "a name too long to check out")
    (git! repo "branch" "unwritable")
    (git! repo "reset" "-q" "--hard" "HEAD~1")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-failed-task-branch-attempt-leaves-nothing-behind
  (fs/with-temp-dir [root {}]
    (testing "given a post-checkout hook that fails → the error, and no task
              branch, directory or worktree entry is left"
      (let [{:keys [result repo path]} (provisioned (fs/path root "a") "HEAD~1" {} #(failing-hook! % false))]
        (is (= :worktree-create-failed (get-in result [:error :code])) (pr-str (:error result)))
        (is (= "" (git! repo "branch" "--list" "task-demo")))
        (is (not (fs/exists? path)))
        (is (not (fs/exists? (fs/path repo ".git" "worktrees" "task-demo"))))))
    (testing "given a base whose checkout fails → the error, and no task branch
              is left"
      (let [{:keys [result repo path]} (provisioned (fs/path root "b") "unwritable" {} unwritable-branch!)]
        (is (= :worktree-create-failed (get-in result [:error :code])) (pr-str (:error result)))
        (is (= "" (git! repo "branch" "--list" "task-demo")))
        (is (not (fs/exists? path)))))
    (testing "given a governed placeholder and a hook that fails only on a branch
              checkout → the detached fallback is made at the task's path, and
              no task branch is left"
      (let [{:keys [result repo path host-head]} (provisioned (fs/path root "c") "HEAD~1" {:detached-fallback? true}
                                                              #(failing-hook! % true))]
        (is (:ok? result) (pr-str (:error result)))
        (is (= :detached-head (get-in result [:data :fallback :kind])))
        (is (= host-head (git! path "rev-parse" "HEAD")))
        (is (= "" (git! repo "branch" "--list" "task-demo")))))))

(deftest ^{:stratum 1} test-a-local-worktree-fails-closed
  (fs/with-temp-dir [root {}]
    (testing "given a base branch that does not exist → an error naming it, and
              no worktree is made"
      (let [{:keys [result path repo]} (provisioned (fs/path root "a") "no-such-base" {} (fn [_]))]
        (is (= :worktree-base-missing (get-in result [:error :code])))
        (is (str/includes? (get-in result [:error :message]) "no-such-base"))
        (is (not (fs/exists? path)))
        (is (= "" (git! repo "branch" "--list" "task-demo")))))
    (testing "given a locked task-branch ref → an error naming the lock, which stays"
      (let [{:keys [result repo]} (provisioned (fs/path root "b") "HEAD~1" {} lock-task-ref!)
            lock (str (fs/path repo ".git" "refs" "heads" "task-demo.lock"))]
        (is (= :worktree-branch-locked (get-in result [:error :code])) (pr-str (:error result)))
        (is (str/includes? (get-in result [:error :message]) "refs/heads/task-demo.lock"))
        (is (fs/exists? lock))))))

(deftest ^{:stratum 1} test-a-governed-placeholder-records-its-fallback
  (fs/with-temp-dir [root {}]
    (testing "given a governed placeholder at a missing base → it is made at the
              host's HEAD, with :base-sha nil and its :fallback"
      (let [{:keys [result host-head path]} (provisioned (fs/path root "a") "no-such-base"
                                                         {:detached-fallback? true} (fn [_]))]
        (is (:ok? result) (pr-str (:error result)))
        (is (nil? (get-in result [:data :base-sha])))
        (is (= :detached-head (get-in result [:data :fallback :kind])))
        (is (= "no-such-base" (get-in result [:data :fallback :base-ref])))
        (is (= host-head (git! path "rev-parse" "HEAD")))
        (is (= "" (git! path "branch" "--show-current")) "a detached HEAD, no task branch")))))

(deftest ^{:stratum 1} test-a-base-only-origin-has-is-used-at-origins-sha
  (fs/with-temp-dir [root {}]
    (let [{:keys [clone develop-sha]} (clone-with-remote-only! root "origin")]
      (doseq [[task opts] [["task-local" {}] ["task-governed" {:detached-fallback? true}]]
              :let [result (provision/create-worktree (str (fs/path root "worktrees")) clone task "develop" opts)
                    path   (str (fs/path root "worktrees" task))]]
        (testing (str "given " task " and a develop only origin has → the task branch at
                       origin/develop, not a local develop")
          (is (:ok? result) (pr-str (:error result)))
          (is (= {:base-sha develop-sha :base-source :remote-tracking}
                 (select-keys (:data result) [:base-sha :base-source])))
          (is (nil? (get-in result [:data :fallback])))
          (is (= task (git! path "branch" "--show-current")))
          (is (= develop-sha (git! path "rev-parse" "HEAD")))))
      (is (= "" (git! clone "branch" "--list" "develop")) "no local branch of the base's name"))))

(deftest ^{:stratum 1} test-a-base-named-like-a-path-or-an-option-is-read-only-as-a-commit
  (fs/with-temp-dir [root {}]
    (let [{:keys [clone develop-sha]} (clone-with-remote-only! root "origin" "docs"
                                                               {"a.txt" "a" "docs/readme.md" "r"})]
      (testing "given a base named docs, a directory in the repo and a branch only
                origin has → the task branch at origin/docs"
        (let [result (provision/create-worktree (str (fs/path root "worktrees")) clone "task-docs" "docs" {})]
          (is (fs/directory? (fs/path clone "docs")))
          (is (:ok? result) (pr-str (:error result)))
          (is (= {:base-sha develop-sha :base-source :remote-tracking}
                 (select-keys (:data result) [:base-sha :base-source])))
          (is (= develop-sha (git! (str (fs/path root "worktrees" "task-docs")) "rev-parse" "HEAD")))))
      (testing "given a base named --show-toplevel, which plain rev-parse reads as
                an option → the base is refused, and no worktree is made"
        (let [result (provision/create-worktree (str (fs/path root "worktrees")) clone "task-opt" "--show-toplevel" {})]
          (is (= :worktree-base-missing (get-in result [:error :code])))
          (is (not (fs/exists? (fs/path root "worktrees" "task-opt")))))))))

(deftest ^{:stratum 1} test-a-repo-with-no-origin-fails-closed-naming-its-remotes
  (fs/with-temp-dir [root {}]
    (testing "given a repo whose only remote is upstream → an error naming it, and
              no worktree or branch is made"
      (let [{:keys [clone]} (clone-with-remote-only! root "upstream")
            result          (provision/create-worktree (str (fs/path root "worktrees")) clone "task-demo" "develop" {})]
        (is (= :worktree-base-missing (get-in result [:error :code])))
        (is (= ["upstream"] (get-in result [:error :data :remotes])))
        (is (str/includes? (get-in result [:error :message]) "upstream"))
        (is (not (fs/exists? (fs/path root "worktrees" "task-demo"))))
        (is (= "" (git! clone "branch" "--list" "develop")))
        (is (= "" (git! clone "branch" "--list" "task-demo")))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.worktree-base-fail-closed-test))
