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
(ns ai.miniforge.pr-lifecycle.pr-worktree-integration-test
  "Which programs git runs when a PR is checked out for its review, with
   real local repositories. The global config is a file of the test's, and
   no system config is read."
  (:require
   [ai.miniforge.cli.main.commands.pr-review.rule-source :as rule-source]
   [ai.miniforge.compliance-scanner.scan-diff-plan :as diff-plan]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [git! repo!]]
   [ai.miniforge.pr-lifecycle.review-scheduler :as sut]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pr-number
  "The PR, whose head the origin has as `refs/pull/<n>/head`."
  7)

(defn- ^{:stratum 0} with-global-config
  "Call `f` while Miniforge's git calls read `file` as the global config,
   and no system config."
  [file f]
  (let [env (assoc (shell/parent-env) "GIT_CONFIG_NOSYSTEM" "1" "GIT_CONFIG_GLOBAL" file)]
    (with-redefs [shell/parent-env (constantly env)] (f))))

(defn- ^{:stratum 0} notes
  "What the review's `worktree` has in notes.txt."
  [worktree]
  (slurp (str (fs/path worktree "notes.txt"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reviewed
  "The result of a review of the PR that `with-pr` made, which calls `read`
   with its worktree's path."
  [{:keys [repo sha]} read]
  (sut/with-pr-worktree repo pr-number sha (comp read :worktree-path)))

(defn- ^{:stratum 1} with-pr
  "Call `f` with a `:repo` from before the PR, the PR's head `:sha`, which
   adds the script a.sh, the `:marker` that script makes, and the file of
   the `:global` config. Git writes a.sh before notes.txt, which the repo's
   attributes put through a filter `mine` that no config names yet."
  [f]
  (let [root   (str (fs/create-temp-dir {:prefix "pr-worktree"}))
        path   #(str (fs/path root %))
        origin (path "origin.git") marker (path "ran") global (path "global")]
    (try
      (with-global-config global
        (fn []
          (let [repo (repo! (path "repo") {"notes.txt" "base"})
                _    (spit (str (fs/path repo "a.sh")) (str "touch '" marker "'\n"))
                _    (spit (str (fs/path repo "notes.txt")) "head")
                _    (git! repo "add" "-A")
                _    (git! repo "commit" "-q" "-m" "head")
                sha  (git! repo "rev-parse" "HEAD")]
            (git! root "init" "-q" "--bare" origin)
            (git! repo "remote" "add" "origin" origin)
            (git! repo "push" "-q" "origin" (str sha ":refs/pull/" pr-number "/head"))
            (git! repo "reset" "-q" "--hard" "HEAD~1")
            (spit (str (fs/path repo ".git/info/attributes")) "notes.txt filter=mine\n")
            (f {:repo repo :sha sha :marker marker :global global}))))
      (finally (fs/delete-tree root)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-git-runs-only-the-operator-s-programs
  (with-pr
    (fn [{:keys [repo marker global] :as pr}]
      (let [included (str (fs/path repo ".git/for-worktrees"))]
        (spit included "[filter \"mine\"]\n\tsmudge = sh a.sh\n")
        (doseq [[given k v] [["a file with a filter, included for its other worktrees alone" "includeIf.gitdir:**/worktrees/**.path" included]
                             ["a filter" "filter.mine.smudge" "sh a.sh"]
                             ["a hook" "hook.mine.command" "sh a.sh"]
                             ["a program that sends origin's commits" "remote.origin.uploadpack" (str "touch '" marker "'; git-upload-pack")]]
                :let  [says (if (= included v) "filter.mine.smudge" k)]]
          (testing (str "given " given " in the repository's own config → an error that names it, no program runs, and no worktree is left")
            (git! repo "config" k v)
            (let [{:keys [error] :as result} (reviewed pr notes)]
              (is (dag/err? result))
              (is (= :review-config-refused (:code error)))
              (is (str/includes? (str (:message error)) says)))
            (is (not (fs/exists? marker)))
            (is (= 1 (count (str/split-lines (git! repo "worktree" "list")))))
            (git! repo "config" "--unset" k)))
        (testing "given the filter in the global config → it runs on the PR's files"
          (git! repo "config" "--file" global "filter.mine.smudge" "tr a-z A-Z")
          (is (= "HEAD" (get-in (reviewed pr notes) [:data :result]))))))))

(deftest ^{:stratum 2} test-git-stays-out-of-submodules
  (with-pr
    (fn [{:keys [repo marker global] :as pr}]
      (let [module (repo! (fs/path repo "module") {"m.txt" "m"})]
        (git! module "remote" "add" "origin" module)
        (git! module "config" "remote.origin.uploadpack" (str "touch '" marker "'; git-upload-pack"))
        (spit (str (fs/path repo ".gitmodules")) (str "[submodule \"module\"]\n\tpath = module\n\turl = " module "\n"))
        (git! repo "add" ".gitmodules" "module")
        (git! repo "commit" "-q" "-m" "module")
        (git! repo "config" "fetch.recurseSubmodules" "true")
        (git! repo "config" "--file" global "protocol.file.allow" "always")
        (testing "given a submodule whose own config names a program, and fetches that reach submodules → the review runs, and the program does not"
          (is (= "head" (get-in (reviewed pr notes) [:data :result])))
          (is (not (fs/exists? marker))))))))

(deftest ^{:stratum 2} test-the-review-reads-the-pr-s-own-commit
  (with-pr
    (fn [{:keys [repo sha] :as pr}]
      (let [base (git! repo "rev-parse" "HEAD")
            changed #{"a.sh" "notes.txt"}
            read (juxt notes #(diff-plan/git-diff-name-only % base) #(set (rule-source/changed-files % base))
                       #(str/includes? (str (diff-plan/git-diff % base)) "\n+head\n"))]
        (testing "given a local replacement of the PR's commit → the files, the changed paths and the diff are those of the commit the review reports"
          (git! repo "replace" sha base)
          (is (= ["head" changed changed true] (get-in (reviewed pr read) [:data :result]))))))))

(deftest ^{:stratum 2} test-the-review-keeps-to-its-repository
  (with-pr
    (fn [{:keys [repo marker] :as pr}]
      (let [other (repo! (fs/path (fs/parent repo) "other") {"notes.txt" "other"})
            state #(vector (git! other "for-each-ref") (git! other "worktree" "list") (git! other "status" "--porcelain"))
            before (state)
            env (assoc (shell/parent-env)
                       "GIT_DIR" (str (fs/path other ".git")) "GIT_WORK_TREE" other
                       "GIT_CONFIG_COUNT" "1" "GIT_CONFIG_KEY_0" "filter.mine.smudge" "GIT_CONFIG_VALUE_0" "sh a.sh; cat")]
        (testing "given variables that name another repository and a program → the PR is reviewed, the other repository is as before, and the program does not run"
          (is (= "head" (with-redefs [shell/parent-env (constantly env)]
                          (get-in (reviewed pr notes) [:data :result]))))
          (is (= before (state)))
          (is (not (fs/exists? marker))))))))

(deftest ^{:stratum 2} test-no-worktree-is-added-under-a-config-that-is-refused
  (with-pr
    (fn [{:keys [repo sha]}]
      (testing "given a hook in the repository's own config when the worktree is about to be added → an error, before git adds it"
        (let [worktree (fs/path (fs/parent repo) "worktree")]
          (git! repo "fetch" "-q" "origin" (str "refs/pull/" pr-number "/head"))
          (git! repo "config" "hook.mine.command" "sh a.sh")
          (is (= :review-config-refused (get-in (sut/add-pr-worktree! repo sha worktree) [:error :code])))
          (is (not (fs/exists? worktree))))))))
