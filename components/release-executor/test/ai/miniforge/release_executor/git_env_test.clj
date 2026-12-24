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

(defn- ^{:stratum 0} pinned-git!
  "`git!` with objects pinned as push-commit! pins them
   (`git/pinned-object-args` and `git/pinned-object-env`), as the fix
   loop's object reads run."
  [dir & args]
  (str/trim (str (:out (apply process/sh
                              {:dir (str dir)
                               :env (merge (shell/without-repository-env (System/getenv))
                                           git/pinned-object-env)}
                              "git" (concat git/pinned-object-args args))))))

(defn- ^{:stratum 0} graft-file!
  "Write `worktree`'s .git/info/grafts so commit `child` has the parents
   `parent` and `extra`; returns the file's path."
  [worktree child parent extra]
  (let [grafts (str (fs/path worktree ".git" "info" "grafts"))]
    (spit grafts (str child " " parent " " extra "\n"))
    grafts))

(def ^{:stratum 0} graph-position-bytes
  "Bytes of a parent's position in a commit-graph record."
  4)

(def ^{:stratum 0} graph-generation-bytes
  "Bytes of the generation data in a commit-graph record."
  8)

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

(defn- ^{:stratum 1} replace-parent!
  "Give commit `child` in `worktree` the second parent `extra` with a
   replace ref (`git replace --graft`), as a process that can write the
   git dir could."
  [worktree child extra]
  (git! worktree "replace" "--graft" child (git! worktree "rev-parse" (str child "^")) extra))

(defn- ^{:stratum 1} graft-parent!
  "Give commit `child` in `worktree` the second parent `extra` with a
   .git/info/grafts line, as a process that can write the git dir could."
  [worktree child extra]
  (graft-file! worktree child (git! worktree "rev-parse" (str child "^")) extra))

(defn- ^{:stratum 1} bitmap-parent!
  "Give commit `child` in `worktree` the second parent `extra` in a pack
   bitmap, as a process that can write the git dir could: under a graft,
   pack every object with a bitmap index, then remove the graft. The
   objects stay as they are."
  [worktree child extra]
  (let [grafts (graft-file! worktree child (git! worktree "rev-parse" (str child "^")) extra)]
    (process/sh {:dir (str worktree) :env (shell/without-repository-env (System/getenv)) :in ""}
                "git" "pack-objects" "--revs" "--all" "--write-bitmap-index" "-q" ".git/objects/pack/pack")
    (fs/delete grafts)))

(defn- ^{:stratum 1} graph-parent!
  "Give commit `child` in `worktree` the second parent `extra` in the
   commit-graph file, as a process that can write the git dir could; the
   objects stay as they are. The file lists its commits' ids in order,
   then one record per commit: tree id, first parent and second parent
   (a position in that list each), and the generation."
  [worktree child extra]
  (git! worktree "tag" "graph-extra" extra)
  (git! worktree "commit-graph" "write" "--reachable")
  (let [ids    (vec (sort (str/split-lines (git! worktree "rev-list" "--all"))))
        width  (quot (count child) 2)
        size   (+ width graph-position-bytes graph-position-bytes graph-generation-bytes)
        graph  (fs/path worktree ".git" "objects" "info" "commit-graph")
        data   (java.nio.file.Files/readAllBytes graph)
        hex    (apply str (map (partial format "%02x") data))
        ids-at (quot (str/index-of hex (first ids)) 2)
        record (+ ids-at (* width (count ids)) (* size (.indexOf ids child)))
        second-parent (+ record width graph-position-bytes)]
    (git! worktree "tag" "-d" "graph-extra")
    (.putInt (java.nio.ByteBuffer/wrap data) (int second-parent) (int (.indexOf ids extra)))
    (fs/delete graph)
    (java.nio.file.Files/write graph data (make-array java.nio.file.OpenOption 0))))

(defn- ^{:stratum 1} graph-tree!
  "Make the commit-graph file of `worktree` record `tree` as commit
   `child`'s root tree, as a process that can write the git dir could;
   the objects stay as they are. See graph-parent! for the layout."
  [worktree child tree]
  (git! worktree "tag" "graph-child" child)
  (git! worktree "commit-graph" "write" "--reachable")
  (let [ids    (vec (sort (str/split-lines (git! worktree "rev-list" "--all"))))
        width  (quot (count child) 2)
        size   (+ width graph-position-bytes graph-position-bytes graph-generation-bytes)
        graph  (fs/path worktree ".git" "objects" "info" "commit-graph")
        data   (java.nio.file.Files/readAllBytes graph)
        hex    (apply str (map (partial format "%02x") data))
        ids-at (quot (str/index-of hex (first ids)) 2)
        record (+ ids-at (* width (count ids)) (* size (.indexOf ids child)))
        raw    (byte-array (map #(unchecked-byte (Integer/parseInt (apply str %) 16)) (partition 2 tree)))]
    (git! worktree "tag" "-d" "graph-child")
    (System/arraycopy raw 0 data record width)
    (fs/delete graph)
    (java.nio.file.Files/write graph data (make-array java.nio.file.OpenOption 0))))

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
        (testing "a pre-push hook in the hooks directory does not run, as the push passes --no-verify"
          (let [marker  (str (fs/path base "pre-push-ran"))
                hook    (fs/path worktree ".git" "hooks" "pre-push")
                checked (commit! "no-verify\n")]
            (fs/create-dirs (fs/parent hook))
            (spit (str hook) (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
            (fs/set-posix-file-permissions hook "rwx------")
            (is (:success? (git/push-commit! worktree checked "fix/x" nil nil)))
            (is (not (fs/exists? marker)))
            (fs/delete hook)))
        (testing "a hook the repository's config defines, on reference-transaction: the push is refused, naming it, and the hook never runs"
          (let [marker (str (fs/path base "config-hook-ran"))
                pushed (git! remote "rev-parse" "fix/x")
                held   (commit! "held\n")]
            (git! worktree "config" "hook.marker.command" (str "touch '" marker "'"))
            (git! worktree "config" "hook.marker.event" "reference-transaction")
            (let [refused (git/push-commit! worktree held "fix/x" nil nil)]
              (is (not (:success? refused)))
              (is (str/includes? (str (:error refused)) "hook.marker.command")))
            (is (not (fs/exists? marker)))
            (is (= pushed (git! remote "rev-parse" "fix/x")))
            (git! worktree "config" "--remove-section" "hook.marker")
            (testing "one set on the command line, outside the repository's config, does not stop the push"
              (is (:success? (git/push-commit! worktree held "fix/x" nil ["-c" "hook.cl.command=true"]))))
            (testing "one in the worktree's own config is refused too"
              (git! worktree "config" "extensions.worktreeConfig" "true")
              (git! worktree "config" "--worktree" "hook.wt.command" (str "touch '" marker "'"))
              (is (str/includes? (str (:error (git/push-commit! worktree held "fix/x" nil nil))) "hook.wt.command"))
              (git! worktree "config" "--worktree" "--remove-section" "hook.wt")
              (git! worktree "config" "--unset" "extensions.worktreeConfig"))
            (testing "one in a file the repository's config includes is refused too"
              (let [included (str (fs/path base "hooks.cfg"))]
                (spit included (str "[hook \"inc\"]\n\tcommand = touch '" marker "'\n"))
                (git! worktree "config" "include.path" included)
                (is (str/includes? (str (:error (git/push-commit! worktree held "fix/x" nil nil))) "hook.inc.command"))
                (git! worktree "config" "--unset" "include.path")))
            (testing "a hook with no name (`hook.command`, `hook.event`) is refused too"
              (git! worktree "config" "hook.command" (str "touch '" marker "'"))
              (git! worktree "config" "hook.event" "reference-transaction")
              (is (str/includes? (str (:error (git/push-commit! worktree held "fix/x" nil nil))) "hook.command"))
              (git! worktree "config" "--unset" "hook.command")
              (git! worktree "config" "--unset" "hook.event"))
            (testing "an enabled key alone, which can turn back on a hook another config defines, is refused too"
              (git! worktree "config" "hook.en.enabled" "true")
              (is (str/includes? (str (:error (git/push-commit! worktree held "fix/x" nil nil))) "hook.en.enabled"))
              (git! worktree "config" "--remove-section" "hook.en"))
            (testing "an event key alone, whose command another config could define, is refused too"
              (git! worktree "config" "hook.ev.event" "reference-transaction")
              (let [error (str (:error (git/push-commit! worktree held "fix/x" nil nil)))]
                (is (str/includes? error "hook.ev.event"))
                (is (str/includes? error "config sets hook keys")))
              (git! worktree "config" "--remove-section" "hook.ev"))
            (is (not (fs/exists? marker)))))
        (testing "with push.gpgSign set and a remote that offers signed pushes, the push runs no signing program"
          (let [marker (str (fs/path base "push-signer-ran"))
                signer (str (fs/path base "signer"))
                signed (commit! "signed\n")]
            (spit signer (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
            (fs/set-posix-file-permissions signer "rwx------")
            (git! remote "config" "receive.certNonceSeed" "fake-seed")
            (doseq [[k v] {"push.gpgSign" "true" "gpg.format" "openpgp" "gpg.program" signer}]
              (git! worktree "config" k v))
            (is (:success? (git/push-commit! worktree signed "fix/x" nil nil)))
            (is (= signed (git! remote "rev-parse" "fix/x")))
            (is (not (fs/exists? marker)))
            (git! worktree "config" "--unset" "push.gpgSign")))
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

(deftest ^{:stratum 2} push-commit-sends-only-the-commit-s-own-parents-test
  (doseq [[source give-parent!] [["a replace ref" replace-parent!]
                                  ["a graft" graft-parent!]
                                  ["the commit-graph file" graph-parent!]
                                  ["a pack bitmap" bitmap-parent!]]]
    (testing (str "a second parent that " source " gives the commit is neither read nor pushed")
      (let [base     (fs/create-temp-dir {:prefix "release-push-parents-"})
            worktree (repo! (fs/path base "worktree") "init")
            remote   (str (fs/path base "remote.git"))]
        (try
          (git! base "init" "-q" "--bare" remote)
          (git! worktree "remote" "add" "origin" remote)
          (git! worktree "checkout" "-q" "-b" "fix/x")
          (git! worktree "push" "-q" "origin" "fix/x")
          (let [fix      (commit-text! worktree "fixed\n")
                intruder (git! worktree "commit-tree" (str fix "^{tree}") "-m" "intruder: fake-credential")]
            (give-parent! worktree fix intruder)
            (is (= "3" (git! worktree "rev-list" "--use-bitmap-index" "--count" fix))
                "git's history walk sees the second parent")
            (is (= "2" (pinned-git! worktree "rev-list" "--count" fix))
                "a walk with objects pinned does not")
            (is (:success? (git/push-commit! worktree fix "fix/x" nil nil)))
            (is (= fix (git! remote "rev-parse" "fix/x")))
            (is (= "" (git! remote "cat-file" "-t" intruder)) "the remote never received the second parent"))
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 2} push-commit-sends-the-commit-s-own-tree-test
  (testing "a root tree the commit-graph file gives the commit is not pushed, while git's own push sends it"
    (let [base     (fs/create-temp-dir {:prefix "release-push-tree-"})
          worktree (repo! (fs/path base "worktree") "init")
          remote   (str (fs/path base "remote.git"))
          plain    (str (fs/path base "plain.git"))]
      (try
        (git! base "init" "-q" "--bare" remote)
        (git! base "init" "-q" "--bare" plain)
        (git! worktree "remote" "add" "origin" remote)
        (git! worktree "remote" "add" "plain" plain)
        (git! worktree "checkout" "-q" "-b" "fix/x")
        (let [init   (git! worktree "rev-parse" "HEAD")
              tip    (commit-text! worktree "tip\n")
              ;; the fix's real tree is init's, which the remote holds
              fix    (git! worktree "commit-tree" (str init "^{tree}") "-p" tip "-m" "fix")
              cred   (str (fs/path base "cred"))
              blob   (do (spit cred "fake-credential\n") (git! worktree "hash-object" "-w" cred))
              forged (str/trim (:out (process/sh {:dir (str worktree) :in (str "100644 blob " blob "\tsecret.txt\n")
                                                  :env (shell/without-repository-env (System/getenv))}
                                                 "git" "mktree")))]
          (git! worktree "push" "-q" "origin" "fix/x")
          (git! worktree "push" "-q" "plain" "fix/x")
          (graph-tree! worktree fix forged)
          (is (:success? (git/push-commit! worktree fix "fix/x" nil nil)))
          (is (= fix (git! remote "rev-parse" "fix/x")))
          (is (= "" (git! remote "cat-file" "-t" blob)) "the pinned push did not send the forged tree's blob")
          (git! worktree "push" "-q" "plain" (str fix ":refs/heads/fix/x"))
          (is (= "blob" (git! plain "cat-file" "-t" blob)) "git's own push, to a second remote, sent it"))
        (finally (fs/delete-tree base))))))
