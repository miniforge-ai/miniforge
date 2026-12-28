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
(ns ai.miniforge.release-executor.git-env-test
  "The host-mode git calls act on the worktree they run in, even when this
   process's environment binds git to another repository (as a git hook's
   environment does), and push-commit! sends the commit it names."
  (:require
   [ai.miniforge.git-env.interface :as git-env]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git in `dir` with the repository-binding variables removed;
   returns trimmed stdout."
  [dir & args]
  (str/trim (str (:out (apply process/sh
                              {:dir (str dir) :env (git-env/without-repository-env (System/getenv))}
                              "git" args)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repo!
  "A repository at `dir` with one commit whose message is `message`."
  [dir message]
  (fs/create-dirs dir)
  (git! dir "init" "-q")
  (git! dir "config" "user.email" "t@example.com")
  (git! dir "config" "user.name" "t")
  (git! dir "config" "commit.gpgsign" "false")
  (git! dir "config" "tag.gpgsign" "false")
  (spit (str (fs/path dir "a.txt")) (str message "\n"))
  (git! dir "add" "a.txt")
  (git! dir "commit" "-q" "-m" message)
  (str dir))

(defn- ^{:stratum 1} commit-text!
  "Write `text` to a.txt in `worktree`, commit it, and return the commit."
  [worktree text]
  (spit (str (fs/path worktree "a.txt")) text)
  (git! worktree "commit" "-q" "-am" text)
  (git! worktree "rev-parse" "HEAD"))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} git-calls-ignore-a-git-dir-bound-to-another-repository-test
  (let [base     (fs/create-temp-dir {:prefix "release-git-env-"})
        other    (repo! (fs/path base "other") "other")
        worktree (repo! (fs/path base "worktree") "init")
        remote   (str (fs/path base "remote.git"))
        bound    (assoc (into {} (System/getenv))
                        "GIT_DIR" (str (fs/path other ".git"))
                        "GIT_WORK_TREE" other
                        "GIT_INDEX_FILE" (str (fs/path other ".git" "index")))]
    (try
      (git! base "init" "-q" "--bare" remote)
      (git! worktree "remote" "add" "origin" remote)
      (git! worktree "checkout" "-q" "-b" "fix/x")
      (spit (str (fs/path worktree "a.txt")) "fixed\n")
      (git! worktree "add" "a.txt")
      (with-redefs [shell/parent-env (constantly bound)]
        (testing "the commit lands in the worktree"
          (let [result (git/commit-changes! worktree "fix: in the worktree")]
            (is (:success? result))
            (is (= "fix: in the worktree" (git! worktree "log" "-1" "--format=%s")))
            (is (= "other" (git! other "log" "-1" "--format=%s")))))
        (testing "the push sends the worktree's branch"
          (is (:success? (git/push-branch! worktree "fix/x")))
          (is (= (git! worktree "rev-parse" "HEAD") (git! remote "rev-parse" "fix/x")))))
      (finally (fs/delete-tree base)))))

(deftest ^{:stratum 2} push-commit-sends-the-named-commit-test
  (let [base     (fs/create-temp-dir {:prefix "release-push-commit-"})
        worktree (repo! (fs/path base "worktree") "init")
        remote   (str (fs/path base "remote.git"))
        store    {:objects (str (fs/path worktree ".git" "objects"))}
        commit!  (partial commit-text! worktree)]
    (try
      (git! base "init" "-q" "--bare" remote)
      (git! worktree "remote" "add" "origin" remote)
      (git! worktree "checkout" "-q" "-b" "fix/x")
      (git! worktree "push" "-q" "origin" "fix/x")
      (let [init (git! worktree "rev-parse" "HEAD")
            fix  (commit! "fixed\n")
            later (commit! "later\n")]
        (testing "the remote gets the named commit, not the one the local branch names"
          (is (:success? (git/push-commit! worktree fix "fix/x" nil nil store init)))
          (is (= fix (git! remote "rev-parse" "fix/x"))))
        (testing "a branch named exactly the commit's id, pointing at a later commit, does not change what is pushed"
          (git! worktree "branch" fix later)
          (is (:success? (git/push-commit! worktree fix "fix/x" nil nil store fix)))
          (is (= fix (git! remote "rev-parse" "fix/x")))
          (git! worktree "branch" "-D" fix))
        (testing "a ref name or an abbreviated id is refused, as the commit or as the lease"
          (is (not (:success? (git/push-commit! worktree "HEAD" "fix/x" nil nil store fix))))
          (is (not (:success? (git/push-commit! worktree (subs fix 0 12) "fix/x" nil nil store fix))))
          (is (not (:success? (git/push-commit! worktree fix "fix/x" nil nil store (subs fix 0 12))))))
        (testing "a branch name starting with '-', which git would take, is refused"
          (is (not (:success? (git/push-commit! worktree fix "-x" nil nil store fix))))
          (is (str/blank? (git! remote "for-each-ref" "refs/heads/-x"))))
        (testing "a push whose lease names a commit other than the branch's is rejected, with no graft hint in the error"
          (let [rejected (git/push-commit! worktree init "fix/x" nil nil store init)]
            (is (not (:success? rejected)))
            (is (str/includes? (str (:error rejected)) "stale info"))
            (is (not (str/includes? (str (:error rejected)) "graft")))))
        (is (= fix (git! remote "rev-parse" "fix/x")))
        (testing "with push.followTags set, an annotated tag on the pushed history is not sent"
          (git! worktree "config" "push.followTags" "true")
          (git! worktree "tag" "-a" "-m" "fake annotation" "v-fake" init)
          (is (= "v-fake" (git! worktree "tag" "--list")) "the tag the push must not send")
          (git! worktree "reset" "-q" "--hard" fix)
          (let [next-fix (commit! "next\n")]
            (is (:success? (git/push-commit! worktree next-fix "fix/x" nil nil store fix)))
            (is (= next-fix (git! remote "rev-parse" "fix/x")))
            (is (= "" (git! remote "tag" "--list")))))
        (testing "with push.recurseSubmodules=only set, the commit still reaches the remote"
          (git! worktree "config" "push.recurseSubmodules" "only")
          (let [after (commit! "after\n")]
            (is (:success? (git/push-commit! worktree after "fix/x" nil nil store (git! remote "rev-parse" "fix/x"))))
            (is (= after (git! remote "rev-parse" "fix/x")))))
        (testing "a replace ref that turns the commit's id into a tag on another commit does not change what is pushed"
          (let [replaced (commit! "replaced\n")
                parent (str replaced "~1")
                other (git! worktree "commit-tree" (str parent "^{tree}") "-p" parent "-m" "other")]
            (git! worktree "tag" "-a" "-m" "fake annotation" "v-other" other)
            (git! worktree "replace" "-f" replaced (git! worktree "rev-parse" "v-other"))
            (is (:success? (git/push-commit! worktree replaced "fix/x" nil nil store (git! remote "rev-parse" "fix/x"))))
            (is (= replaced (git! remote "rev-parse" "fix/x")))))
        (testing "a branch deleted on the remote meanwhile is refused by the lease, and stays deleted"
          (let [tip (git! remote "rev-parse" "fix/x")]
            (git! remote "update-ref" "-d" "refs/heads/fix/x")
            (let [refused (git/push-commit! worktree (commit! "again\n") "fix/x" nil nil store tip)]
              (is (str/includes? (str (:error refused)) "stale info"))
              (is (str/blank? (git! remote "for-each-ref" "refs/heads/fix/x")))))))
      (finally (fs/delete-tree base)))))
