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
(ns ai.miniforge.release-executor.push-config-integration-test
  "push-commit! runs no program the repository names: it refuses a push
   when the repository's config defines a hook, or when git cannot list
   that config (it fails, is interrupted, cannot start, or reads a FIFO
   no process writes until the listing's deadline), and it runs neither a
   pre-push hook nor a push signer. Project tests: each builds real
   repositories and pushes, which takes longer than a brick test may."
  (:require
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! marker-script! own-store pushed-repo!]]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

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

(deftest ^{:stratum 0} push-commit-refuses-a-config-that-defines-hooks-test
  (testing "a hook the repository's config defines, on reference-transaction: the push is refused, naming it, and the hook never runs"
    (let [{:keys [base worktree remote]} (pushed-repo! "release-config-hooks-")
          marker (str (fs/path base "config-hook-ran"))
          pushed (git! remote "rev-parse" branch)
          held   (commit-text! worktree "held\n")
          refusal #(str (:error (git/push-commit! worktree held branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))]
      (try
        (git! worktree "config" "hook.marker.command" (str "touch '" marker "'"))
        (git! worktree "config" "hook.marker.event" "reference-transaction")
        (let [refused (git/push-commit! worktree held branch nil nil (own-store worktree) (git! remote "rev-parse" branch))]
          (is (not (:success? refused)))
          (is (str/includes? (str (:error refused)) "hook.marker.command")))
        (is (not (fs/exists? marker)))
        (is (= pushed (git! remote "rev-parse" branch)))
        (git! worktree "config" "--remove-section" "hook.marker")
        (testing "one set on the command line, outside the repository's config, does not stop the push"
          (is (:success? (git/push-commit! worktree held branch nil ["-c" "hook.cl.command=true"]
                                           (own-store worktree) (git! remote "rev-parse" branch)))))
        (testing "one in the worktree's own config is refused too"
          (git! worktree "config" "extensions.worktreeConfig" "true")
          (git! worktree "config" "--worktree" "hook.wt.command" (str "touch '" marker "'"))
          (is (str/includes? (refusal) "hook.wt.command"))
          (git! worktree "config" "--worktree" "--remove-section" "hook.wt")
          (git! worktree "config" "--unset" "extensions.worktreeConfig"))
        (testing "one in a file the repository's config includes is refused too"
          (let [included (str (fs/path base "hooks.cfg"))]
            (spit included (str "[hook \"inc\"]\n\tcommand = touch '" marker "'\n"))
            (git! worktree "config" "include.path" included)
            (is (str/includes? (refusal) "hook.inc.command"))
            (git! worktree "config" "--unset" "include.path")))
        (testing "a hook with no name (`hook.command`, `hook.event`) is refused too"
          (git! worktree "config" "hook.command" (str "touch '" marker "'"))
          (git! worktree "config" "hook.event" "reference-transaction")
          (is (str/includes? (refusal) "hook.command"))
          (git! worktree "config" "--unset" "hook.command")
          (git! worktree "config" "--unset" "hook.event"))
        (testing "an enabled key alone, which can turn back on a hook another config defines, is refused too"
          (git! worktree "config" "hook.en.enabled" "true")
          (is (str/includes? (refusal) "hook.en.enabled"))
          (git! worktree "config" "--remove-section" "hook.en"))
        (testing "an event key alone, whose command another config could define, is refused too"
          (git! worktree "config" "hook.ev.event" "reference-transaction")
          (let [error (refusal)]
            (is (str/includes? error "hook.ev.event"))
            (is (str/includes? error (msg/t :push/config-hooks {:keys "hook.ev.event"}))))
          (git! worktree "config" "--remove-section" "hook.ev"))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} push-commit-refuses-a-config-it-cannot-list-test
  (let [{:keys [base worktree remote]} (pushed-repo! "release-config-listing-")
        pushed (git! remote "rev-parse" branch)
        held   (commit-text! worktree "held\n")]
    (try
      (testing "a config git cannot list, any non-zero exit, stops the push"
        (let [run shell/run-bounded
              refusal "fake config error"
              failing (fn [args opts]
                        (if (some #{"config"} args)
                          {:exit 1 :out "" :err refusal}
                          (run args opts)))]
          (with-redefs [shell/run-bounded failing]
            (is (str/includes? (str (:error (git/push-commit! worktree held branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))
                               refusal)))))
      (testing "an interrupt during the listing stops the push and leaves the interrupt flag set"
        (let [ran (atom [])]
          (with-redefs [shell/run-bounded (fn [args _]
                                            (swap! ran conj args)
                                            (.interrupt (Thread/currentThread))
                                            {:exit shell/interrupted-exit-code :out "" :err "interrupted" :interrupted? true})]
            ;; Read the flag before any assertion: `is` clears a pending interrupt.
            (let [refused      (git/push-commit! worktree held branch nil nil (own-store worktree) (git! remote "rev-parse" branch))
                  interrupted? (Thread/interrupted)]
              (is interrupted? "the flag is still set")
              (is (str/includes? (str (:error refused)) (msg/t :push/config-interrupted)))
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
            (is (str/includes? (str (:error (git/push-commit! worktree held branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))
                               "fake start failure"))
            (is (not-any? #(some #{"push"} %) @ran) "the push never started"))))
      (testing "the remote branch never moved"
        (is (= pushed (git! remote "rev-parse" branch))))
      (finally (fs/delete-tree base)))))

(deftest ^{:stratum 0} push-commit-runs-no-pre-push-hook-or-signer-test
  (let [{:keys [base worktree remote]} (pushed-repo! "release-push-programs-")]
    (try
      (testing "a pre-push hook in the hooks directory does not run, as the push passes --no-verify"
        (let [marker  (str (fs/path base "pre-push-ran"))
              hook    (fs/path worktree ".git" "hooks" "pre-push")
              checked (commit-text! worktree "no-verify\n")]
          (fs/create-dirs (fs/parent hook))
          ;; The repository's own value, so a global or system core.hooksPath cannot send git elsewhere.
          (git! worktree "config" "core.hooksPath" (str (fs/parent hook)))
          (marker-script! hook marker)
          (is (:success? (git/push-commit! worktree checked branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))
          (is (not (fs/exists? marker)))
          (fs/delete hook)))
      (testing "with push.gpgSign set and a remote that offers signed pushes, the push runs no signing program"
        (let [marker (str (fs/path base "push-signer-ran"))
              signer (str (fs/path base "signer"))
              signed (commit-text! worktree "signed\n")]
          (marker-script! signer marker)
          (git! remote "config" "receive.certNonceSeed" "fake-seed")
          (doseq [[k v] {"push.gpgSign" "true" "gpg.format" "openpgp" "gpg.program" signer}]
            (git! worktree "config" k v))
          (is (:success? (git/push-commit! worktree signed branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))
          (is (= signed (git! remote "rev-parse" branch)))
          (is (not (fs/exists? marker)))))
      (finally (fs/delete-tree base)))))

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} push-commit-refuses-a-config-that-includes-a-fifo-test
  (testing "a config that includes a FIFO no process writes: the listing stops at its deadline, the push is refused, and the remote branch never moves"
    (let [{:keys [base worktree remote]} (pushed-repo! "release-config-fifo-")
          pushed (git! remote "rev-parse" branch)
          held   (commit-text! worktree "held\n")
          fifo   (str (fs/path base "config.fifo"))]
      (try
        (is (zero? (:exit (process/sh "mkfifo" fifo))))
        (git! worktree "config" "include.path" fifo)
        (with-redefs [git/config-list-timeout-ms test-listing-timeout-ms]
          (let [push    (future (git/push-commit! worktree held branch nil nil (own-store worktree) (git! remote "rev-parse" branch)))
                refused (deref push fifo-wait-ms nil)]
            ;; A listing with no deadline still waits on the FIFO: free it so the test ends.
            (release-fifo! fifo push)
            (is (some? refused) "the push did not return in time: git waited on the FIFO")
            (is (str/includes? (str (:error refused))
                               (msg/t :push/config-timed-out {:timeout-ms test-listing-timeout-ms})))
            (is (not (:timed-out? refused)) "no push ran, so its outcome is known")))
        (is (= pushed (git! remote "rev-parse" branch)))
        (finally (fs/delete-tree base))))))
