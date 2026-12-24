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
                              {:dir (str dir) :env (shell/without-repository-env (System/getenv))}
                              "git" args)))))

(def ^{:stratum 0} test-listing-timeout-ms
  "The config listing's deadline in the FIFO test: room for a real
   listing, and short enough to keep the test quick."
  1000)

(def ^{:stratum 0} fifo-wait-ms
  "How long the FIFO test waits for the push before it opens the FIFO
   itself: far past `test-listing-timeout-ms`, so only a listing with no
   deadline, or one longer than this wait, is still waiting then."
  30000)

(def ^{:stratum 0} fifo-release-tries
  "How many times `release-fifo!` opens the FIFO: a push opens the config
   more than once, and each open waits for a writer."
  50)

(def ^{:stratum 0} fifo-hold-ms
  "How long, at most, `release-fifo!` holds the FIFO open, so a git call
   blocked opening it wakes before the writer closes."
  200)

(def ^{:stratum 0} fifo-settle-ms
  "How long `release-fifo!` waits for the push after each release."
  1000)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} release-fifo!
  "Open `fifo` for reading and writing, then close it, until `pending` (a
   future) is done or `fifo-release-tries` pass. A git call blocked
   opening the FIFO then reads end of file. Opening it this way does not
   block, so a test of code that never stops waiting on the FIFO fails
   instead of hanging. Returns at once when `pending` is done."
  [fifo pending]
  (loop [tries fifo-release-tries]
    (when (and (pos? tries) (not (future-done? pending)))
      (with-open [_ (java.io.RandomAccessFile. (str fifo) "rw")]
        (deref pending fifo-hold-ms nil))
      (deref pending fifo-settle-ms nil)
      (recur (dec tries)))))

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
          (is (:success? (git/push-commit! worktree fix "fix/x" nil nil)))
          (is (= fix (git! remote "rev-parse" "fix/x"))))
        (testing "a branch named exactly the commit's id, pointing at a later commit, does not change what is pushed"
          (git! worktree "branch" fix later)
          (is (:success? (git/push-commit! worktree fix "fix/x" nil nil)))
          (is (= fix (git! remote "rev-parse" "fix/x")))
          (git! worktree "branch" "-D" fix))
        (testing "a ref name or an abbreviated id is refused"
          (is (not (:success? (git/push-commit! worktree "HEAD" "fix/x" nil nil))))
          (is (not (:success? (git/push-commit! worktree (subs fix 0 12) "fix/x" nil nil)))))
        (testing "a branch name starting with '-', which git would take, is refused"
          (is (not (:success? (git/push-commit! worktree fix "-x" nil nil))))
          (is (str/blank? (git! remote "for-each-ref" "refs/heads/-x"))))
        (testing "a push that is not a fast-forward is rejected, with no graft hint in the error"
          (let [rejected (git/push-commit! worktree init "fix/x" nil nil)]
            (is (not (:success? rejected)))
            (is (not (str/includes? (str (:error rejected)) "graft")))))
        (is (= fix (git! remote "rev-parse" "fix/x")))
        (testing "with push.followTags set, an annotated tag on the pushed history is not sent"
          (git! worktree "config" "push.followTags" "true")
          (git! worktree "tag" "-a" "-m" "fake annotation" "v-fake" init)
          (is (= "v-fake" (git! worktree "tag" "--list")) "the tag the push must not send")
          (git! worktree "reset" "-q" "--hard" fix)
          (let [next-fix (commit! "next\n")]
            (is (:success? (git/push-commit! worktree next-fix "fix/x" nil nil)))
            (is (= next-fix (git! remote "rev-parse" "fix/x")))
            (is (= "" (git! remote "tag" "--list")))))
        (testing "with push.recurseSubmodules=only set, the commit still reaches the remote"
          (git! worktree "config" "push.recurseSubmodules" "only")
          (let [after (commit! "after\n")]
            (is (:success? (git/push-commit! worktree after "fix/x" nil nil)))
            (is (= after (git! remote "rev-parse" "fix/x")))))
        (testing "a replace ref that turns the commit's id into a tag on another commit does not change what is pushed"
          (let [replaced (commit! "replaced\n")
                parent (str replaced "~1")
                other (git! worktree "commit-tree" (str parent "^{tree}") "-p" parent "-m" "other")]
            (git! worktree "tag" "-a" "-m" "fake annotation" "v-other" other)
            (git! worktree "replace" "-f" replaced (git! worktree "rev-parse" "v-other"))
            (is (:success? (git/push-commit! worktree replaced "fix/x" nil nil)))
            (is (= replaced (git! remote "rev-parse" "fix/x")))))
        (testing "a branch deleted on the remote meanwhile is created again"
          (git! remote "update-ref" "-d" "refs/heads/fix/x")
          (let [again (commit! "again\n")]
            (is (:success? (git/push-commit! worktree again "fix/x" nil nil)))
            (is (= again (git! remote "rev-parse" "fix/x"))))))
      (finally (fs/delete-tree base)))))

(deftest ^{:stratum 2} push-commit-refuses-a-config-it-cannot-list-test
  (let [base     (fs/create-temp-dir {:prefix "release-config-listing-"})
        worktree (repo! (fs/path base "worktree") "init")
        remote   (str (fs/path base "remote.git"))]
    (try
      (git! base "init" "-q" "--bare" remote)
      (git! worktree "remote" "add" "origin" remote)
      (git! worktree "checkout" "-q" "-b" "fix/x")
      (git! worktree "push" "-q" "origin" "fix/x")
      (let [pushed (git! remote "rev-parse" "fix/x")
            held   (commit-text! worktree "held\n")]
        (testing "a config git cannot list, any non-zero exit, stops the push"
          (let [run shell/run-bounded
                refusal "fake config error"
                failing (fn [args opts]
                          (if (some #{"config"} args)
                            {:exit 1 :out "" :err refusal}
                            (run args opts)))]
            (with-redefs [shell/run-bounded failing]
              (is (str/includes? (str (:error (git/push-commit! worktree held "fix/x" nil nil))) refusal)))))
        (testing "a config that includes a FIFO no process writes: the listing stops at its deadline and the push is refused"
          (let [fifo (str (fs/path base "config.fifo"))]
            (is (zero? (:exit (process/sh "mkfifo" fifo))))
            (git! worktree "config" "include.path" fifo)
            (with-redefs [git/config-list-timeout-ms test-listing-timeout-ms]
              (let [push    (future (git/push-commit! worktree held "fix/x" nil nil))
                    refused (deref push fifo-wait-ms nil)]
                ;; A listing with no deadline still waits on the FIFO: free it so the test ends.
                (release-fifo! fifo push)
                (is (some? refused) "the push did not return in time: git waited on the FIFO")
                (is (str/includes? (str (:error refused))
                                   (str "did not list the repository's config within " test-listing-timeout-ms " ms")))
                (is (not (:timed-out? refused)) "no push ran, so its outcome is known")))
            ;; Delete the FIFO first: `git!` has no deadline, and git reads
            ;; the include before it unsets anything.
            (fs/delete-if-exists fifo)
            (git! worktree "config" "--unset" "include.path")))
        (testing "an interrupt during the listing stops the push and sets the interrupt flag again"
          (let [ran (atom [])]
            (with-redefs [shell/run-bounded (fn [args _]
                                              (swap! ran conj args)
                                              (throw (InterruptedException.)))]
              ;; Read the flag before any assertion: `is` clears a pending interrupt.
              (let [refused      (git/push-commit! worktree held "fix/x" nil nil)
                    interrupted? (Thread/interrupted)]
                (is interrupted? "the flag was set again")
                (is (str/includes? (str (:error refused)) "was interrupted"))
                (is (not (:interrupted? refused)) "no push ran, so its outcome is known")
                (is (not-any? #(some #{"push"} %) @ran) "the push never started")))))
        (testing "a listing that cannot start stops the push"
          (let [ran (atom [])
                run shell/run-bounded]
            (with-redefs [shell/run-bounded (fn [args opts]
                                              (swap! ran conj args)
                                              (if (some #{"config"} args)
                                                (throw (java.io.IOException. "fake start failure"))
                                                (run args opts)))]
              (is (str/includes? (str (:error (git/push-commit! worktree held "fix/x" nil nil)))
                                 "fake start failure"))
              (is (not-any? #(some #{"push"} %) @ran) "the push never started"))))
        (testing "the remote branch never moved"
          (is (= pushed (git! remote "rev-parse" "fix/x")))))
      (finally (fs/delete-tree base)))))
