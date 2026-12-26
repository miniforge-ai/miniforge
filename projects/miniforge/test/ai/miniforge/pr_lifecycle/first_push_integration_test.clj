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
(ns ai.miniforge.pr-lifecycle.first-push-integration-test
  "The push that opens a PR carries one commit, which holds only the
   agent's files and which the fix gates passed.
   Project tests: they build repositories and run git against them."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [commit-text! git! legacy-remote! marker-script! pushed-repo!]]
   [ai.miniforge.pr-lifecycle.fix-objects-fixtures :refer [fake-credential]]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} base-branch
  "The branch the PR merges into, which the release executor takes when
   origin names no default."
  "main")

(def ^{:private true :stratum 0} task
  "The task whose PR is opened."
  {:task/id "task-1" :task/title "Add b"})

(def ^{:private true :stratum 0} pr-branch
  "The branch the controller makes for `task`: its default prefix, then
   the start of the task's id."
  "task-task-1")

(def ^{:private true :stratum 0} artifact
  "An agent's work: a file in a new folder, and a change to one the base
   holds."
  {:code/files [{:path "new/b.txt" :content "b\n" :action :create}
                {:path "a.txt" :content "changed\n" :action :modify}]})

(defn- ^{:stratum 0} git-lines
  "The lines git prints in `dir` for `args`."
  [dir & args]
  (remove str/blank? (str/split-lines (apply git! dir args))))

(defn- ^{:stratum 0} refused
  "The error code of an `open-pr!` that did not open a PR, else nil."
  [{:keys [result opened?]}]
  (when-not opened?
    (get-in result [:error :code])))

(defn- ^{:stratum 0} after-branch
  "The answer of `f`, with `change!` called once the PR's branch is made."
  [change! f]
  (with-redefs-fn {#'release/create-branch! (comp (fn [branch] (change!) branch) release/create-branch!)} f))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-base
  "Call `f` with a `pushed-repo!` whose HEAD is also origin's base branch.
   The repositories are deleted afterwards."
  [f]
  (let [{:keys [base worktree] :as repo} (pushed-repo! "first-push-")]
    (try
      (git! worktree "push" "-q" "origin" (str "HEAD:refs/heads/" base-branch))
      (f repo)
      (finally (fs/delete-tree base)))))

(defn- ^{:stratum 1} open-pr!
  "Create the PR for `files` in `worktree`, with GitHub answering that it
   is open. Returns :result, and :opened?, whether GitHub was asked."
  [worktree files]
  (let [opened?    (atom false)
        controller (pr-lifecycle/create-controller "dag" "run" (:task/id task) task :worktree-path worktree)
        result     (with-redefs [release/create-pr! (fn [_path _opts]
                                                      (reset! opened? true)
                                                      {:success? true :pr-number 1 :pr-url "url"})]
                     (pr-lifecycle/create-pr! controller files))]
    {:result result :opened? @opened?}))

(defn- ^{:stratum 1} on-origin
  "The commit `pr-branch` names on origin, or nil when origin has none."
  [{:keys [remote]}]
  (first (git-lines remote "for-each-ref" "--format=%(objectname)" (str "refs/heads/" pr-branch))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-pr-opens-with-one-commit-of-the-agents-files-test
  (testing "given a worktree with a file the agent did not write → origin's new branch is one commit on the base, with the agent's two files changed"
    (with-base
      (fn [{:keys [worktree remote] :as repo}]
        (let [base (git! worktree "rev-parse" "HEAD")]
          (spit (str (fs/path worktree "notes.txt")) "not the agent's\n")
          (let [{:keys [result]} (open-pr! worktree artifact)
                sha              (on-origin repo)]
            (is (dag/ok? result) (pr-str result))
            (is (= sha (get-in result [:data :pr/head-sha])))
            (is (= base (git! remote "show" "-s" "--format=%P" sha)))
            (is (= ["a.txt" "new/b.txt"] (git-lines remote "diff" "--name-only" base sha)))
            (is (= "changed" (git! remote "show" (str sha ":a.txt"))))
            (is (str/includes? (git! remote "show" "-s" "--format=%B" sha) (:task/title task)))))))))

(deftest ^{:stratum 2} files-a-gate-refuses-open-no-pr-test
  (testing "given a file with a credential → no PR is opened, origin gets no branch, and the error does not repeat it"
    (with-base
      (fn [{:keys [worktree] :as repo}]
        (let [{:keys [result] :as opened}
              (open-pr! worktree {:code/files [{:path "b.txt" :content (str fake-credential "\n") :action :create}]})]
          (is (= :fix-rejected (refused opened)))
          (is (nil? (on-origin repo)))
          (is (not (str/includes? (pr-str result) fake-credential))))))))

(deftest ^{:stratum 2} commits-origin-lacks-open-no-pr-test
  (testing "given a HEAD with a commit the base branch lacks on origin → no PR is opened, and the error names the commit"
    (with-base
      (fn [{:keys [worktree] :as repo}]
        (let [extra                       (commit-text! worktree "unpublished\n")
              {:keys [result] :as opened} (open-pr! worktree artifact)]
          (is (= :unpublished-commits (refused opened)))
          (is (str/includes? (get-in result [:error :message]) extra))
          (is (nil? (on-origin repo)))
          (is (not (fs/exists? (fs/path worktree "new" "b.txt")))))))))

(deftest ^{:stratum 2} a-false-local-record-of-origin-opens-no-pr-test
  (testing "given a commit that origin has on another branch, and a process that records it as origin's base branch → no PR is opened, and the error names the commit"
    (with-base
      (fn [{:keys [worktree] :as repo}]
        (let [extra (commit-text! worktree "unreviewed\n")
              _     (git! worktree "push" "-q" "origin" (str extra ":refs/heads/other"))
              {:keys [result] :as opened}
              (after-branch #(git! worktree "update-ref" (str "refs/remotes/origin/" base-branch) extra)
                            #(open-pr! worktree artifact))]
          (is (= :unpublished-commits (refused opened)))
          (is (str/includes? (get-in result [:error :message]) extra))
          (is (nil? (on-origin repo))))))))

(deftest ^{:stratum 2} a-base-that-moves-on-meanwhile-still-gets-the-pr-test
  (testing "given a commit on origin's base branch that the worktree has not fetched → the PR is opened"
    (with-base
      (fn [{:keys [worktree remote]}]
        (let [base-ref (str "refs/heads/" base-branch)
              moved    (git! remote "-c" "user.name=t" "-c" "user.email=t@example.com"
                             "commit-tree" (str base-ref "^{tree}") "-p" base-ref "-m" "moved")]
          (is (dag/ok? (:result (after-branch #(git! remote "update-ref" base-ref moved)
                                              #(open-pr! worktree artifact))))))))))

(deftest ^{:stratum 2} another-branch-checked-out-meanwhile-is-left-alone-test
  (doseq [[given step change! code]
          [["checks out another branch at the same commit while the base is fetched" #'release/run-bounded
            #(git! % "checkout" "-q" "other") :branch-not-checked-out]
           ["checks out another branch at the same commit once the files are written" #'fix-loop/apply-fix-to-worktree
            #(git! % "checkout" "-q" "other") nil]
           ["makes the PR's branch a symbolic ref to another once the files are written" #'fix-loop/apply-fix-to-worktree
            #(git! % "symbolic-ref" (str "refs/heads/" pr-branch) "refs/heads/other") nil]]]
    (testing (str "given a process that " given
                  " → that branch stays, and the PR's branch is where origin has it, or nothing is written")
      (with-base
        (fn [{:keys [worktree] :as repo}]
          (git! worktree "branch" "other")
          (let [base   (git! worktree "rev-parse" "HEAD")
                opened (with-redefs-fn {step (comp (fn [result] (change! worktree) result) @step)}
                         #(open-pr! worktree artifact))]
            (is (= code (refused opened)))
            (is (= base (git! worktree "rev-parse" "other")))
            (is (= (if code [base nil false] [(on-origin repo) (on-origin repo) true])
                   [(git! worktree "rev-parse" pr-branch) (on-origin repo) (fs/exists? (fs/path worktree "new" "b.txt"))]))))))))

(deftest ^{:stratum 2} an-artifact-that-moves-origin-opens-no-pr-test
  (doseq [[given setting legacy?] [["origin's push address" "[remote \"origin\"]\n\tpushurl = %2$s\n" false]
                                   ["what origin's address stands for" "[url \"%2$s\"]\n\tinsteadOf = %1$s\n" false]
                                   ["what the address of an origin in a file of its own stands for"
                                    "[url \"%2$s\"]\n\tinsteadOf = %1$s\n" true]]]
    (testing (str "given an artifact that changes " given " in a file that the checkout's config includes → no PR is opened, and neither repository gets the branch")
      (with-base
        (fn [{:keys [base worktree remote] :as repo}]
          (let [elsewhere (str (fs/path base "elsewhere.git"))
                shared    {:path "shared.gitconfig" :content (format setting remote elsewhere) :action :create}]
            (git! base "clone" "-q" "--bare" remote elsewhere)
            (when legacy?
              (git! worktree "remote" "remove" "origin")
              (legacy-remote! worktree "origin" remote))
            (git! worktree "config" "include.path" "../shared.gitconfig")
            (is (= :remotes-changed (refused (open-pr! worktree {:code/files [shared]}))))
            (is (= [nil nil] (map on-origin [repo {:remote elsewhere}])))))))))

(deftest ^{:stratum 2} a-git-that-cannot-start-is-an-error-test
  (testing "given a worktree deleted before the base is fetched → the error is returned, not thrown"
    (with-base
      (fn [{:keys [worktree]}]
        (let [run release/run-bounded]
          (with-redefs [release/run-bounded (fn [& args] (fs/delete-tree worktree) (apply run args))]
            (is (= :git-failed (refused (open-pr! worktree artifact))))))))))

(deftest ^{:stratum 2} a-staged-file-of-another-writer-opens-no-pr-test
  (testing "given a file someone else staged → no PR is opened, and that file is still staged"
    (with-base
      (fn [{:keys [worktree] :as repo}]
        (spit (str (fs/path worktree "staged.txt")) "not the agent's\n")
        (git! worktree "add" "staged.txt")
        (is (= :stage-failed (refused (open-pr! worktree artifact))))
        (is (nil? (on-origin repo)))
        (is (= ["staged.txt"] (git-lines worktree "diff" "--cached" "--name-only")))))))

(deftest ^{:stratum 2} a-branch-origin-already-has-is-left-alone-test
  (testing "given origin already has the PR's branch → the push is refused, and that branch stays"
    (with-base
      (fn [{:keys [worktree remote] :as repo}]
        (let [taken (git! worktree "rev-parse" "HEAD")]
          (git! worktree "push" "-q" remote (str taken ":refs/heads/" pr-branch))
          (is (= :push-failed (refused (open-pr! worktree artifact))))
          (is (= taken (on-origin repo))))))))

(deftest ^{:stratum 2} a-program-in-the-config-opens-no-pr-test
  (doseq [[named setting code] [["a hook" "[hook \"marker\"]\n\tevent = post-index-change\n\tcommand = " :push-failed]
                                ["a filter" "[filter \"x\"]\n\tclean = " :rebase-failed]]
          [given agents?] [["in a file that the checkout's config includes" false]
                           ["that an artifact writes to such a file" true]]]
    (testing (str "given " named " " given " → no PR is opened, and no git command ran it")
      (with-base
        (fn [{:keys [base worktree] :as repo}]
          (let [marker (str (fs/path base "program-ran"))
                shared {:path "shared.gitconfig" :content (str setting "touch '" marker "'\n") :action :create}]
            (spit (str (fs/path worktree ".git" "info" "attributes")) "* filter=x\n")
            (git! worktree "config" "include.path" "../shared.gitconfig")
            (when-not agents? (spit (str (fs/path worktree (:path shared))) (:content shared)))
            (is (= code (refused (open-pr! worktree (if agents? {:code/files [shared]} artifact)))))
            (is (not (fs/exists? marker)))
            (is (nil? (on-origin repo)))
            (is (not (fs/exists? (fs/path worktree "new" "b.txt"))))))))))

(deftest ^{:stratum 2} no-commit-or-push-hook-runs-test
  (testing "given hooks for a commit and a push in the checkout → none runs"
    (with-base
      (fn [{:keys [base worktree]}]
        (let [marker (str (fs/path base "hook-ran"))]
          (doseq [hook ["pre-commit" "prepare-commit-msg" "post-commit" "pre-push"]]
            (marker-script! (fs/path worktree ".git" "hooks" hook) marker))
          (is (dag/ok? (:result (open-pr! worktree artifact))))
          (is (not (fs/exists? marker))))))))
