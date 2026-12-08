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
(ns ai.miniforge.agent.file-artifacts-task-changes-test
  "A worktree artifact lists each changed path once, under one action,
   however the task diff and the current snapshot report it. Dogfood run
   15: a file created in one round and edited in the next was listed
   twice, and the reviewer reported the duplicate."
  (:require
   [ai.miniforge.agent.file-artifacts :as sut]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private round-1-content
  "A file's content as an earlier round committed it."
  "(ns a)")

(def ^{:stratum 0} ^:private round-2-content
  "The same file's content after the current round edited it."
  "(ns a)\n(def x 1)")

(defn- ^{:stratum 0} git!
  "Run git in `dir` with hooks and signing off, so the host's git config
   cannot fail a fixture commit."
  [dir & args]
  (apply shell/sh "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
         "-c" "user.email=test@test" "-c" "user.name=test" "-C" dir args))

(defn- ^{:stratum 0} exec-result
  "An executor result: success with `stdout`, or a failed command when
   `stdout` is nil."
  [stdout]
  (if stdout
    {:ok? true :data {:exit-code 0 :stdout stdout}}
    {:ok? false :data {:exit-code 1 :stdout ""}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} task-repo
  "A temp git repo holding `files` ({path content}), not yet committed."
  [files]
  (let [dir (str (java.nio.file.Files/createTempDirectory
                  "file-artifacts-task-changes-"
                  (into-array java.nio.file.attribute.FileAttribute [])))]
    (git! dir "init" "-q")
    (doseq [[path content] files]
      (spit (io/file dir path) content))
    dir))

(defn- ^{:stratum 1} commit-round!
  "Stage everything in `dir` and commit it, as phase-boundary persistence
   commits a round's work. Returns the new HEAD."
  [dir message]
  (git! dir "add" "-A")
  (git! dir "commit" "-q" "-m" message)
  (str/trim (:out (git! dir "rev-parse" "HEAD"))))

(defn- ^{:stratum 1} capsule-exec
  "An executor stub for a capsule whose task diff and `git status` print
   `diff-out` and `status-out`, and whose files hold `contents`
   ({path content})."
  [diff-out status-out contents]
  (let [cat-out (update-keys contents #(str "cat " (sut/shell-quote %)))]
    (fn [_ _ command _]
      (exec-result (cond
                     (str/starts-with? command "git status") status-out
                     (str/starts-with? command "git diff") diff-out
                     :else (get cat-out command))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} committed-then-edited-file-is-one-create
  (testing "given a file an earlier round created and committed, edited
            since → one :create entry with the edited content"
    (let [dir (task-repo {"README.md" "base"})
          base (commit-round! dir "base")]
      (spit (io/file dir "a.clj") round-1-content)
      (commit-round! dir "round 1")
      (spit (io/file dir "a.clj") round-2-content)
      (is (= [{:path "a.clj" :content round-2-content :action :create}]
             (:code/files (sut/collect-worktree-files dir [base])))))))

(deftest ^{:stratum 2} base-file-deleted-then-recreated-is-one-modify
  (testing "given a base file a round deleted in a commit and re-created
            untracked → one :modify entry, not a delete and a create"
    (let [dir (task-repo {"b.clj" round-1-content})
          base (commit-round! dir "base")]
      (git! dir "rm" "-q" "b.clj")
      (commit-round! dir "round 1")
      (spit (io/file dir "b.clj") round-2-content)
      (is (= [{:path "b.clj" :content round-2-content :action :modify}]
             (:code/files (sut/collect-worktree-files dir [base])))))))

(deftest ^{:stratum 2} base-file-replaced-before-commit-is-one-modify
  (testing "given a base file `git rm`ed and re-created with no commit
            between → one :modify entry with the new content"
    (let [dir (task-repo {"b.clj" round-1-content})
          base (commit-round! dir "base")]
      (git! dir "rm" "-q" "b.clj")
      (spit (io/file dir "b.clj") round-2-content)
      (is (= [{:path "b.clj" :content round-2-content :action :modify}]
             (:code/files (sut/collect-worktree-files dir [base])))))))

(deftest ^{:stratum 2} round-file-replaced-before-commit-is-one-create
  (testing "given a file an earlier round created and committed, then
            `git rm`ed and re-created → one :create entry"
    (let [dir (task-repo {"README.md" "base"})
          base (commit-round! dir "base")]
      (spit (io/file dir "c.clj") round-1-content)
      (commit-round! dir "round 1")
      (git! dir "rm" "-q" "c.clj")
      (spit (io/file dir "c.clj") round-2-content)
      (is (= [{:path "c.clj" :content round-2-content :action :create}]
             (:code/files (sut/collect-worktree-files dir [base])))))))

(deftest ^{:stratum 2} capsule-base-file-replaced-before-commit-is-one-modify
  (testing "given a capsule whose diff deletes a base file the snapshot
            shows deleted and untracked → one :modify entry"
    (let [exec! (capsule-exec "D\tsrc/b.clj\n" "D  src/b.clj\n?? src/b.clj\n"
                              {"src/b.clj" round-2-content})]
      (is (= [{:path "src/b.clj" :content round-2-content :action :modify}]
             (:code/files (sut/collect-worktree-files-via-executor
                           exec! :executor :env "/work" ["base-sha"])))))))

(deftest ^{:stratum 2} capsule-committed-then-edited-file-is-one-create
  (testing "given a capsule whose diff adds a file the snapshot shows
            modified → one :create entry"
    (let [exec! (capsule-exec "A\tsrc/a.clj\n" " M src/a.clj\n"
                              {"src/a.clj" round-2-content})]
      (is (= [{:path "src/a.clj" :content round-2-content :action :create}]
             (:code/files (sut/collect-worktree-files-via-executor
                           exec! :executor :env "/work" ["base-sha"])))))))
