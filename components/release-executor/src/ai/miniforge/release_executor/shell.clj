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
(ns ai.miniforge.release-executor.shell
  "Deadline-bounded runner for the host-mode release calls that talk to a
   remote: git fetch, git push, and gh; for some local git calls that read
   config (the push's config listing, `git remote get-url`), which a FIFO
   in the config can block; and, through the interface, for the fix path's
   local git calls (pr-lifecycle's `bounded-git`).

   `babashka.process/shell` waits for the child with no deadline and
   inherits stdin. A stalled connection, or a credential prompt in an
   interactive terminal, then blocks the release phase for good; nothing
   above it enforces a phase deadline. `run-bounded` instead:

   - gives the child empty stdin by default and GIT_TERMINAL_PROMPT=0 /
     GH_PROMPT_DISABLED=1, so git and gh fail rather than prompt;
   - waits at most `timeout-ms`, then kills the child, its descendants, and
     any process seen as a descendant while it ran (git forks ssh and
     git-remote-https; killing git alone orphans them), and closes the
     output pipes so no reader thread is left blocked;
   - reports a timeout as data: a non-zero :exit, :timed-out? true, the
     message in :err, and a :timeout anomaly in :anomaly;
   - kills the child the same way when the calling thread is interrupted,
     and starts no child on a thread already interrupted; either way it
     reports the interrupt as data, with the thread's interrupt flag set."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-timeout-ms
  "Deadline for one remote-facing git or gh call, from
   config/release-executor/timeouts.edn. A call still running after it is
   treated as hung."
  (get timeouts-config/timeouts :release-executor/default-timeout-ms))

(def ^{:stratum 0} timeout-exit-code
  "Exit code reported for a call killed at its deadline. Matches coreutils
   timeout(1) and dag-executor's runtime process helpers."
  124)

(def ^{:stratum 0} interrupted-exit-code
  "Exit code reported for a call an interrupt ended or kept from starting.
   No process exits with it, and it is neither 0 nor the 1 some git
   commands use for a difference."
  -1)

(def ^{:stratum 0} non-interactive-env
  "Environment that makes git and gh fail instead of waiting for terminal
   input. ssh reads passphrase and host-key prompts from /dev/tty, which
   these do not cover; the deadline bounds those."
  {"GIT_TERMINAL_PROMPT" "0"
   "GH_PROMPT_DISABLED"  "1"})

(defn ^{:stratum 0} parent-env
  "The environment children start from: this process's. A function so
   tests can supply a fixed environment."
  []
  (into {} (System/getenv)))

(def ^{:stratum 0} repository-env-vars
  "What `git rev-parse --local-env-vars` prints: the variables that bind a
   git command to one repository, which git itself clears when it moves
   to another. A child that inherits one (a git hook exports GIT_DIR,
   GIT_INDEX_FILE and others) acts on that repository, not on the
   worktree it runs in. The 15 names of git 2.40 and later, then
   GIT_INTERNAL_SUPER_PREFIX, which git 2.11 through 2.39 also list; the
   same list #2013 strips in the test launchers. A list, not the `GIT_`
   prefix: GIT_SSH_COMMAND, GIT_CONFIG_GLOBAL and the author and
   committer variables bind no repository."
  ["GIT_ALTERNATE_OBJECT_DIRECTORIES" "GIT_CONFIG" "GIT_CONFIG_PARAMETERS"
   "GIT_CONFIG_COUNT" "GIT_OBJECT_DIRECTORY" "GIT_DIR" "GIT_WORK_TREE"
   "GIT_IMPLICIT_WORK_TREE" "GIT_GRAFT_FILE" "GIT_INDEX_FILE"
   "GIT_NO_REPLACE_OBJECTS" "GIT_REPLACE_REF_BASE" "GIT_PREFIX"
   "GIT_SHALLOW_FILE" "GIT_COMMON_DIR" "GIT_INTERNAL_SUPER_PREFIX"])

(defn ^{:stratum 0} trace-env-var?
  "True for git's tracing variables: GIT_TRACE, GIT_TRACE_* (CURL, PACKET,
   REDACT, ...), GIT_TRACE2*, and GIT_CURL_VERBOSE. With a credential in a
   child's environment, GIT_TRACE_CURL or GIT_CURL_VERBOSE can write the
   Authorization header to a log, and GIT_TRACE_REDACT=0 turns git's
   default redaction off."
  [var-name]
  (or (str/starts-with? var-name "GIT_TRACE")
      (= "GIT_CURL_VERBOSE" var-name)))

(def ^{:stratum 0} poll-ms
  "How often a running call's descendants are recorded. A helper whose
   parent exits (git-remote-https, a credential helper) is reparented and
   no longer listed as a descendant, so the kill set is collected while
   the tree is still intact."
  100)

(def ^{:stratum 0} drain-grace-ms
  "How long, after the kill, to wait for the stdout/stderr readers to end
   before cancelling them."
  2000)

(defn- ^{:stratum 0} descendants-of
  "Current descendants of `proc` as ProcessHandles."
  [^Process proc]
  (vec (.. proc descendants (toArray))))

(defn- ^{:stratum 0} signalable?
  "True when `handle` may be killed: a pid above 1 that is not this JVM's.
   Checked before every kill here, so no handle can reach init or the JVM
   itself."
  [^java.lang.ProcessHandle handle]
  (let [pid (.pid handle)]
    (and (> pid 1) (not= pid (.pid (java.lang.ProcessHandle/current))))))

(defn ^{:stratum 0} stop-data
  "The :timed-out? or :interrupted? flag and the anomaly of a
   `run-bounded` or `shell-unless-interrupted` result, to carry into a
   failure; {} when the call was neither stopped at its deadline nor
   interrupted."
  [run-result]
  (select-keys run-result [:timed-out? :interrupted? :anomaly]))

(defn- ^{:stratum 0} command-label
  "The program and its next two argv words (\"git push -u\", \"gh pr
   create\"), for messages. For git the two words follow its global
   options (those taking a value with it, and any other word starting
   with -), so the label names the subcommand (\"git cat-file --batch\"). Later
   words can carry a PR body, so they are left out."
  [[program & more]]
  (let [words (if (= "git" program)
                (loop [[word & others :as all] more]
                  (cond
                    (#{"-c" "-C" "--git-dir" "--work-tree" "--namespace" "--config-env" "--attr-source"} word)
                    (recur (rest others))
                    (and word (str/starts-with? (str word) "-")) (recur others)
                    :else                                         all))
                more)]
    (str/join " " (cons program (take 2 words)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} without-repository-env
  "`env` (a map) without `repository-env-vars`."
  [env]
  (apply dissoc (into {} env) repository-env-vars))

(defn- ^{:stratum 1} wait-recording-descendants
  "Wait up to `timeout-ms` for `done`, recording `proc`'s descendants every
   `poll-ms`. Returns [result observed-handles], with result ::timeout when
   the deadline passed first and ::interrupted when the calling thread was
   interrupted while waiting."
  [^Process proc done timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop [observed #{}]
      (let [observed (into observed (descendants-of proc))
            left     (- deadline (System/currentTimeMillis))
            result   (if (pos? left)
                       (try (deref done (min poll-ms left) ::pending)
                            (catch InterruptedException _ ::interrupted))
                       ::timeout)]
        (if (= ::pending result)
          (recur observed)
          [result observed])))))

(defn- ^{:stratum 1} destroy-all!
  "Forcibly kill every recorded descendant still alive, `proc`'s current
   descendants, then `proc`, each only when `signalable?`. ProcessHandle
   checks the start time, so a recorded pid reused by an unrelated process
   is not killed. Same approach as phase-software-factory verify's helper;
   dag-executor's version is not on its public interface."
  [^Process proc observed]
  (doseq [^java.lang.ProcessHandle h (into (set observed) (descendants-of proc))
          :when (signalable? h)]
    (.destroyForcibly h))
  (when (signalable? (.toHandle proc))
    (.destroyForcibly proc)))

(defn- ^{:stratum 1} release-readers!
  "Close `proc`'s stdout/stderr pipes so the futures copying them end even
   when a process that escaped the kill still holds the write side, wait up
   to `drain-grace-ms`, then cancel whatever is left. Returns true when
   every reader ended on its own. An interrupt ends the wait: the readers
   are cancelled, the flag is set again, and it returns false."
  [proc done]
  (let [^Process p (:proc proc)
        readers    [done (:out proc) (:err proc)]
        deadline   (+ (System/currentTimeMillis) drain-grace-ms)]
    (.close (.getInputStream p))
    (.close (.getErrorStream p))
    (try
      (loop []
        (cond
          (every? future-done? readers)           true
          (> (System/currentTimeMillis) deadline) (do (run! future-cancel readers) false)
          :else                                   (do (Thread/sleep 20) (recur))))
      (catch InterruptedException _
        (run! future-cancel readers)
        (.interrupt (Thread/currentThread))
        false))))

(defn- ^{:stratum 1} interrupted-result
  "`run-bounded`'s result for a call an interrupt ended (`message-key`
   :shell/interrupted) or kept from starting
   (:shell/interrupted-before-start). It sets the thread's interrupt flag,
   so it comes last: with the flag set, `release-readers!`'s wait would end
   at once."
  [message-key label]
  (let [message (msg/t message-key {:command label})
        anomaly (anomaly/sub-anomaly :unavailable :anomalies.release-executor/interrupted message {:command label})]
    (.interrupt (Thread/currentThread))
    {:exit         interrupted-exit-code
     :out          ""
     :err          message
     :interrupted? true
     :anomaly      anomaly}))

(defn- ^{:stratum 1} timed-out-result
  "`run-bounded`'s result for a call killed at its deadline."
  [label timeout-ms readers-done?]
  (let [message (msg/t :shell/timed-out {:command label :timeout-ms timeout-ms})
        anomaly (anomaly/anomaly :timeout message {:command label :timeout-ms timeout-ms})]
    {:exit          timeout-exit-code
     :out           ""
     :err           message
     :timed-out?    true
     :readers-done? readers-done?
     :anomaly       anomaly}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} local-git-env
  "`parent-env` without `repository-env-vars`: the environment every git
   call here starts from, so each acts on the worktree it runs in."
  []
  (without-repository-env (parent-env)))

(defn ^{:stratum 2} shell-unless-interrupted
  "`process/shell` with `opts` and `args`, except on a thread already
   interrupted: then nothing starts, and the result is `run-bounded`'s
   interrupt data for a call kept from starting, the flag still set.
   `process/shell` on such a thread starts the process and then stops
   waiting for it. An interrupt during the wait still throws
   InterruptedException, as `process/shell` does, and leaves the process
   running."
  [opts & args]
  (if (.isInterrupted (Thread/currentThread))
    (interrupted-result :shell/interrupted-before-start (command-label args))
    (apply process/shell opts args)))

(defn ^{:stratum 2} run-bounded
  "Run argv `args` with `non-interactive-env`, a deadline, and empty stdin
   unless :in gives it.

   opts: :dir, :env (the environment the child starts from; default
   `parent-env` without `repository-env-vars`), :extra-env (merged over
   `non-interactive-env`), :ignore-defaults-env? (pass an empty :extra-env
   with the child's whole :env, so an :extra-env bound in
   `babashka.process/*defaults*` adds nothing; release's own git and gh
   calls set it. Without it that binding is merged over :env, as a caller
   that binds GH_REPO and GH_HOST there expects), :in (stdin text, bytes or file; default empty), :out
   (:string, the default, or :bytes for stdout as bytes; at the deadline
   :out is \"\" either way), :timeout-ms (default `default-timeout-ms`),
   :no-trace? (drop `trace-env-var?` variables from the child's
   environment; set it for any call that carries a credential).

   Returns {:exit :out :err} when the process finishes. At the deadline it
   kills the process, its descendants, and any process recorded as a
   descendant while it ran; closes the output pipes; and returns
   {:exit `timeout-exit-code` :out \"\" :err <message> :timed-out? true
   :anomaly <:timeout anomaly> :readers-done? <bool>}. :readers-done? is
   false when an output reader had to be cancelled. An interrupt of the
   calling thread while it waits kills the same processes and closes the
   pipes; a thread already interrupted starts nothing. Either way it
   returns {:exit `interrupted-exit-code` :out \"\" :err <message>
   :interrupted? true :anomaly <:unavailable anomaly, subtype
   :anomalies.release-executor/interrupted>} with the thread's interrupt
   flag set, so the caller's next bounded call starts nothing either. A
   process that cannot be started throws, as `process/shell` does;
   callers already catch that."
  [args {:keys [dir env extra-env in out timeout-ms no-trace? ignore-defaults-env?]}]
  (let [timeout-ms (or timeout-ms default-timeout-ms)
        label      (command-label args)
        stdin      (or in "")
        stdout     (or out :string)]
    (if (.isInterrupted (Thread/currentThread))
      (interrupted-result :shell/interrupted-before-start label)
      (let [base-env (cond->> (into {} (or env (without-repository-env (parent-env))))
                       no-trace? (into {} (remove #(trace-env-var? (key %)))))
            proc     (apply process/process
                            (cond-> {:in  stdin
                                     :out stdout
                                     :err :string
                                     :env (merge base-env non-interactive-env extra-env)}
                              ignore-defaults-env? (assoc :extra-env {})
                              dir (assoc :dir (str dir)))
                            args)
            ;; bb's process record has no timed deref, so wait on a future.
            done     (future @proc)
            [finished observed] (wait-recording-descendants (:proc proc) done timeout-ms)]
        (if-not (#{::interrupted ::timeout} finished)
          (select-keys finished [:exit :out :err])
          ;; Interrupted or past the deadline: kill and close the pipes first.
          (let [_             (destroy-all! (:proc proc) observed)
                readers-done? (release-readers! proc done)]
            (if (= ::interrupted finished)
              (interrupted-result :shell/interrupted label)
              (timed-out-result label timeout-ms readers-done?))))))))
