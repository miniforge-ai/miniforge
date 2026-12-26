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
(ns ai.miniforge.cli.main.commands.pr-checkout-test
  "Integration tests for the pr-checkout namespace.

   Each test builds real local git repositories; there are no network calls
   and gh is not invoked. The gh lookup (gh-head-ref-name-fn argument) is
   stubbed with a function returning a fixed branch name.

   Coverage:
   - AC1: checkout with core.hooksPath=.githooks and a post-checkout hook
          writing a marker → no marker file after checkout
   - AC2: after checkout, HEAD is at the PR's head commit, on the named
          branch, upstream is origin/<head>
   - AC3: push! with a pre-push hook in the PR's tree → no hook runs,
          origin's branch is updated
   - AC4: PR number with no refs/pull/<n>/head → checkout returns nil
   - AC5: local branch behind PR's head → checkout ends at PR's head
   - AC6: local branch with a commit the PR's head lacks → returns nil,
          branch unchanged"
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.pr-checkout :as sut]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git-plain!
  "Run git in `dir` without hooks-disabled overrides (fixture setup only).
   Returns trimmed stdout. Throws on non-zero exit."
  [dir & args]
  (let [r (apply process/sh {:dir (str dir)} "git" args)]
    (when-not (zero? (:exit r))
      (throw (ex-info (str "git failed: " (str/trim (:err r "")))
                      {:args args :exit (:exit r)})))
    (str/trim (str (:out r "")))))

(defn- ^{:stratum 0} marker-script!
  "Write an executable shell script at `path` that creates `marker-path`."
  [path marker-path]
  (spit (str path) (str "#!/bin/sh\ntouch '" (str marker-path) "'\nexit 0\n"))
  (fs/set-posix-file-permissions path "rwxr-xr-x"))

(defn- ^{:stratum 0} current-branch
  "Return the current branch name in `dir`, or nil when detached."
  [dir]
  (let [r (process/sh {:dir (str dir)} "git" "symbolic-ref" "--short" "HEAD")]
    (when (zero? (:exit r))
      (str/trim (:out r "")))))

(defn- ^{:stratum 0} branch-upstream
  "Return the upstream tracking ref of `branch` in `dir`, or nil."
  [dir branch]
  (let [r (process/sh {:dir (str dir)}
                      "git" "rev-parse" "--abbrev-ref"
                      (str branch "@{upstream}"))]
    (when (zero? (:exit r))
      (str/trim (:out r "")))))

(defn- ^{:stratum 0} stub-head-ref-fn
  "Returns a gh-head-ref-name-fn stub that always returns `branch-name`."
  [branch-name]
  (constantly branch-name))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} configure-git-identity!
  "Set commit identity and signing-off config in `dir`."
  [dir]
  (doseq [[k v] {"user.email"     "t@example.com"
                 "user.name"      "t"
                 "commit.gpgsign" "false"}]
    (git-plain! dir "config" k v)))

(defn- ^{:stratum 1} head-sha
  "Return the SHA that HEAD resolves to in `dir`."
  [dir]
  (git-plain! dir "rev-parse" "HEAD"))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} make-bare-origin
  "Create a fixture for PR checkout tests under a fresh temp directory.

   Structure:
   - base/origin.git  — bare repository
   - base/work/       — non-bare repo for authoring the PR commit
   - base/clone/      — non-bare repo cloned from origin, with
                        core.hooksPath=.githooks configured

   The PR commit (pushed as refs/pull/<pr-number>/head and to origin/main)
   contains:
   - readme.txt
   - .githooks/post-checkout  (executable; writes base/hook-ran on invocation)
   - .githooks/pre-push       (executable; writes base/hook-ran on invocation)

   Returns:
   {:base    absolute path string — caller deletes after test
    :origin  path to the bare origin.git
    :clone   path to the clone
    :pr-sha  SHA of the PR commit
    :marker  absolute path where either hook writes its marker}"
  [pr-number]
  (let [base   (str (fs/create-temp-dir {:prefix "pr-checkout-test-"}))
        origin (str (fs/path base "origin.git"))
        work   (str (fs/path base "work"))
        clone  (str (fs/path base "clone"))
        marker (str (fs/path base "hook-ran"))]
    (git-plain! base "init" "--bare" "-q" origin)
    (fs/create-dirs work)
    (git-plain! work "init" "-q")
    (configure-git-identity! work)
    (git-plain! work "remote" "add" "origin" origin)
    (spit (str (fs/path work "readme.txt")) "PR content\n")
    (fs/create-dirs (fs/path work ".githooks"))
    (marker-script! (fs/path work ".githooks" "post-checkout") marker)
    (marker-script! (fs/path work ".githooks" "pre-push") marker)
    (git-plain! work "add" ".")
    (git-plain! work "commit" "-q" "-m" "PR commit")
    (let [pr-sha (git-plain! work "rev-parse" "HEAD")]
      (git-plain! work "push" "-q" "origin"
                  (str "HEAD:refs/pull/" pr-number "/head"))
      (git-plain! work "push" "-q" "origin" "HEAD:main")
      (git-plain! base "clone" "-q" origin clone)
      (configure-git-identity! clone)
      (git-plain! clone "config" "core.hooksPath" ".githooks")
      {:base base :origin origin :clone clone :pr-sha pr-sha :marker marker})))

(defn- ^{:stratum 2} make-two-commit-fixture
  "Create a fixture with two commits: sha-v1 and sha-v2 (child of v1).
   Only sha-v2 is pushed as refs/pull/<pr-number>/head; sha-v1 is on main.
   Returns {:base :origin :clone :sha-v1 :sha-v2}."
  [pr-number]
  (let [base   (str (fs/create-temp-dir {:prefix "pr-checkout-ff-test-"}))
        origin (str (fs/path base "origin.git"))
        work   (str (fs/path base "work"))
        clone  (str (fs/path base "clone"))]
    (git-plain! base "init" "--bare" "-q" origin)
    (fs/create-dirs work)
    (git-plain! work "init" "-q")
    (configure-git-identity! work)
    (git-plain! work "remote" "add" "origin" origin)
    (spit (str (fs/path work "a.txt")) "v1\n")
    (git-plain! work "add" "a.txt")
    (git-plain! work "commit" "-q" "-m" "v1")
    (let [sha-v1 (git-plain! work "rev-parse" "HEAD")]
      (git-plain! work "push" "-q" "origin" "HEAD:main")
      (spit (str (fs/path work "a.txt")) "v2\n")
      (git-plain! work "commit" "-q" "-am" "v2")
      (let [sha-v2 (git-plain! work "rev-parse" "HEAD")]
        (git-plain! work "push" "-q" "origin"
                    (str "HEAD:refs/pull/" pr-number "/head"))
        (git-plain! base "clone" "-q" origin clone)
        (configure-git-identity! clone)
        {:base base :origin origin :clone clone :sha-v1 sha-v1 :sha-v2 sha-v2}))))

;------------------------------------------------------------------------------ Layer 3

;; AC1 — post-checkout hook must not run
(deftest ^{:stratum 3} checkout-no-post-checkout-hook-test
  (testing "AC1: core.hooksPath=.githooks configured; PR commit adds an executable
            .githooks/post-checkout that writes a marker file; checkout-pr! must
            not invoke the hook"
    (let [{:keys [base clone pr-sha marker]} (make-bare-origin 1)
          branch-fn (stub-head-ref-fn "feature/pr-1")]
      (try
        (let [result (sut/checkout-pr! clone 1 branch-fn)]
          (is (= "feature/pr-1" result))
          (is (= pr-sha (head-sha clone)))
          (is (not (fs/exists? marker))
              "post-checkout hook must not have written the marker"))
        (finally (fs/delete-tree base))))))

;; AC2 — HEAD at PR commit, on named branch, upstream set
(deftest ^{:stratum 3} checkout-sets-head-branch-and-upstream-test
  (testing "AC2: checkout-pr! places HEAD at the PR commit, on the named branch,
            with upstream tracking origin/<head-branch>"
    (let [{:keys [base clone pr-sha]} (make-bare-origin 2)
          head-branch "feature/pr-2"
          branch-fn   (stub-head-ref-fn head-branch)]
      (try
        (let [result (sut/checkout-pr! clone 2 branch-fn)]
          (is (= head-branch result))
          (is (= pr-sha (head-sha clone))
              "HEAD resolves to the PR commit SHA")
          (is (= head-branch (current-branch clone))
              "working tree is on the named branch")
          (is (= (str "origin/" head-branch)
                 (branch-upstream clone head-branch))
              "upstream is origin/<head-branch>"))
        (finally (fs/delete-tree base))))))

;; AC3 — push! runs no pre-push hook and updates origin
(deftest ^{:stratum 3} push-runs-no-pre-push-hook-test
  (testing "AC3: push! with core.hooksPath=.githooks and .githooks/pre-push in the
            checkout tree must not run the hook and must update origin's branch"
    (let [{:keys [base origin clone pr-sha marker]} (make-bare-origin 3)
          branch-fn (stub-head-ref-fn "feature/pr-3")]
      (try
        (sut/checkout-pr! clone 3 branch-fn)
        (is (fs/exists? (fs/path clone ".githooks" "pre-push"))
            "pre-push hook present in working tree before push")
        (let [result (sut/push! clone)]
          (is result "push! returns true on success")
          (is (not (fs/exists? marker))
              "pre-push hook must not have run")
          (is (= pr-sha (git-plain! origin "rev-parse" "feature/pr-3"))
              "origin now has the PR commit on feature/pr-3"))
        (finally (fs/delete-tree base))))))

;; AC4 — no refs/pull/<n>/head → checkout returns nil
(deftest ^{:stratum 3} checkout-missing-pr-ref-returns-nil-test
  (testing "AC4: PR number with no refs/pull/<n>/head on origin → nil"
    (let [{:keys [base clone]} (make-bare-origin 4)
          branch-fn (stub-head-ref-fn "feature/pr-99")]
      (try
        (let [result (sut/checkout-pr! clone 99 branch-fn)]
          (is (nil? result)))
        (finally (fs/delete-tree base))))))

;; AC5 — local branch behind PR head → fast-forward
(deftest ^{:stratum 3} checkout-fast-forwards-branch-behind-test
  (testing "AC5: local branch behind PR head → checkout ends at PR head"
    (let [{:keys [base clone sha-v1 sha-v2]} (make-two-commit-fixture 5)
          head-branch "feature/pr-5"]
      (try
        ;; Create local branch at v1 (behind the PR's v2)
        (git-plain! clone "branch" head-branch sha-v1)
        (let [result (sut/checkout-pr! clone 5 (constantly head-branch))]
          (is (= head-branch result))
          (is (= sha-v2 (head-sha clone))
              "fast-forward ends at the PR head (v2)"))
        (finally (fs/delete-tree base))))))

;; AC6 — local branch diverged → returns nil, branch unchanged
(deftest ^{:stratum 3} checkout-diverged-branch-returns-nil-test
  (testing "AC6: local branch with a commit the PR head lacks → returns nil and
            branch is unchanged"
    (let [{:keys [base clone sha-v1]} (make-two-commit-fixture 6)
          head-branch "feature/pr-6"]
      (try
        ;; Create local branch at v1, then add a diverging commit
        (git-plain! clone "checkout" "-b" head-branch sha-v1)
        (spit (str (fs/path clone "b.txt")) "diverged\n")
        (git-plain! clone "add" "b.txt")
        (git-plain! clone "commit" "-q" "-m" "diverged commit")
        (let [sha-div (git-plain! clone "rev-parse" "HEAD")]
          ;; Switch away so the branch is not checked out when checkout-pr! runs
          (git-plain! clone "checkout" "main")
          (let [result (sut/checkout-pr! clone 6 (constantly head-branch))]
            (is (nil? result) "returns nil for diverged branch")
            (is (= sha-div
                   (git-plain! clone "rev-parse"
                               (str "refs/heads/" head-branch)))
                "branch remains at the diverged commit")))
        (finally (fs/delete-tree base))))))
