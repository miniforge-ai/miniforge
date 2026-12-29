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
(ns ai.miniforge.release-executor.shell-test
  "Tests for the deadline-bounded runner used by host-mode fetch, push and gh."
  (:require
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pid-alive?
  "True while process `pid` exists and has not exited."
  [pid]
  (let [h (java.lang.ProcessHandle/of (long pid))]
    (and (.isPresent h) (.isAlive ^java.lang.ProcessHandle (.get h)))))

(deftest ^{:stratum 0} finished-command-test
  (testing "a command that exits returns its exit code and output"
    (let [r (shell/run-bounded ["sh" "-c" "echo out; echo err >&2; exit 3"] {})]
      (is (= 3 (:exit r)))
      (is (= "out\n" (:out r)))
      (is (= "err\n" (:err r)))
      (is (not (:timed-out? r)))))
  (testing "git and gh prompts are disabled; caller env is merged on top"
    (let [r (shell/run-bounded
             ["sh" "-c" "echo $GIT_TERMINAL_PROMPT $GH_PROMPT_DISABLED $EXTRA"]
             {:extra-env {"EXTRA" "x"}})]
      (is (= "0 1 x" (str/trim (:out r))))))
  (testing ":dir sets the working directory"
    (let [dir (fs/create-temp-dir {:prefix "shell-dir-"})]
      (try
        (is (= (str (fs/canonicalize dir))
               (str/trim (:out (shell/run-bounded ["pwd" "-P"] {:dir dir})))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} test-an-extra-env-bound-in-the-process-defaults-applies-unless-ignored
  (let [bound (fn [opts]
                (binding [process/*defaults* (assoc process/*defaults* :extra-env {"GH_REPO" "o/r" "MF_BOUND" "x"})]
                  (str/trim (:out (shell/run-bounded ["sh" "-c" "echo \"[${GH_REPO-}] ${MF_BOUND-unset}\""]
                                                     (assoc opts :extra-env {"GH_REPO" ""}))))))]
    (testing "given *defaults* binding GH_REPO and another variable in :extra-env → the child sees both, the
              binding over the caller's own"
      (is (= "[o/r] x" (bound {}))))
    (testing "given the same binding and :ignore-defaults-env? → the child sees neither, and a caller's GH_REPO
              cleared stays cleared"
      (is (= "[] unset" (bound {:ignore-defaults-env? true}))))))

(deftest ^{:stratum 0} test-an-extra-env-bound-in-the-process-defaults-is-ignored-by-shell-unless-interrupted
  (testing "given *defaults* binding a variable in :extra-env → a child started through shell-unless-interrupted
            does not see it"
    (binding [process/*defaults* (assoc process/*defaults* :extra-env {"MF_BOUND" "x"})]
      (is (= "unset" (str/trim (:out (shell/shell-unless-interrupted {:out :string :env {"PATH" (System/getenv "PATH")}}
                                                                     "sh" "-c" "echo ${MF_BOUND-unset}"))))))))

(deftest ^{:stratum 0} options-test
  (testing ":env is the environment the child starts from, :in its stdin, and :out :bytes keeps stdout as bytes"
    (let [r (shell/run-bounded ["sh" "-c" "cat; echo \"${ONLY-unset} ${HOME-unset}\""]
                               {:env {"ONLY" "x" "PATH" (System/getenv "PATH")} :in "in\n"})]
      (is (= "in\nx unset\n" (:out r))))
    (is (= "x\n" (:out (shell/run-bounded ["sh" "-c" "echo \"$ONLY\""]
                                          {:env (java.util.HashMap. {"ONLY" "x" "PATH" (System/getenv "PATH")})})))
        "a java.util.Map works as :env")
    (fs/with-temp-dir [dir {}]
      (spit (str (fs/path dir "in")) "file\n")
      (is (= "file\n" (:out (shell/run-bounded ["cat"] {:in (fs/file dir "in")})))))
    (is (= [-1 10] (vec (:out (shell/run-bounded ["printf" "\\377\\n"] {:out :bytes})))))))

(deftest ^{:stratum 0} signalable-test
  (testing "this JVM and pid 1 are never signalled; a child it started may be"
    (let [signalable? #'shell/signalable?
          init  (.orElse (java.lang.ProcessHandle/of 1) nil)
          child (.start (ProcessBuilder. ^java.util.List ["true"]))]
      (.waitFor child)
      (is (not (signalable? (java.lang.ProcessHandle/current))))
      ;; A pid namespace or hidepid can hide pid 1; then there is nothing to check.
      (when init
        (is (not (signalable? init))))
      (is (signalable? (.toHandle child))))))

(deftest ^{:stratum 0} interrupted-thread-starts-nothing-test
  (testing "a thread already interrupted gets the interrupt back as data naming the command, before any start: a program that does not exist is never tried, and the flag stays set"
    (let [dir     (fs/create-temp-dir {:prefix "shell-interrupted-"})
          program (str (fs/path dir "no-such-program"))]
      (try
        (.interrupt (Thread/currentThread))
        ;; Read the flag before any assertion: `is` clears a pending interrupt.
        (let [r     (shell/run-bounded [program "-x"] {})
              flag? (Thread/interrupted)]
          (is flag?)
          (is (:interrupted? r) "a start would have thrown IOException")
          (is (= shell/interrupted-exit-code (:exit r)))
          (is (= "" (:out r)))
          (is (str/includes? (:err r) (str program " -x was not started")))
          (is (= [:unavailable :anomalies.release-executor/interrupted]
                 (mapv (:anomaly r) [:anomaly/type :anomaly/subtype]))))
        (finally
          (Thread/interrupted)
          (fs/delete-tree dir)))))
  (testing "a git command is named by its subcommand, past git's global options"
    (.interrupt (Thread/currentThread))
    (let [r (try (shell/run-bounded ["git" "--git-dir" "/nonexistent/.git" "--no-replace-objects"
                                     "-c" "core.commitGraph=false" "-C" "/nonexistent"
                                     "cat-file" "--batch" "--buffer"] {})
                 (finally (Thread/interrupted)))]
      (is (str/starts-with? (:err r) "git cat-file --batch was not started")))))

(deftest ^{:stratum 0} an-interrupt-ends-the-wait-for-the-readers-test
  (testing "an interrupt while release-readers! waits cancels the readers, sets the flag again and returns false instead of throwing"
    (let [child   (.start (ProcessBuilder. ^java.util.List ["true"]))
          _       (.waitFor child)
          readers (vec (repeatedly 3 #(future (Thread/sleep 60000))))
          release #'shell/release-readers!]
      (.interrupt (Thread/currentThread))
      ;; Read the flag before any assertion: `is` clears a pending interrupt.
      (let [done? (release {:proc child :out (readers 1) :err (readers 2)} (readers 0))
            flag? (Thread/interrupted)]
        (is (false? done?))
        (is flag?)
        (is (every? future-cancelled? readers))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} wait-until-dead
  "Poll up to `ms` for `pid` to exit. Returns true when it has."
  [pid ms]
  (loop [left ms]
    (cond
      (not (pid-alive? pid)) true
      (neg? left)            false
      :else (do (Thread/sleep 50) (recur (- left 50))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} hung-command-is-killed-test
  (testing "a command still running at the deadline is killed with its children
            and reported as a :timeout anomaly"
    (let [dir       (fs/create-temp-dir {:prefix "shell-hang-"})
          child-pid (str (fs/path dir "child.pid"))
          started   (System/currentTimeMillis)]
      (try
        (let [r (shell/run-bounded
                 ["sh" "-c" (str "sleep 30 & echo $! > " child-pid "; wait")]
                 {:timeout-ms 500})
              elapsed (- (System/currentTimeMillis) started)]
          (is (:timed-out? r))
          (is (= shell/timeout-exit-code (:exit r)))
          (is (str/includes? (:err r) "sh -c"))
          (is (= :timeout (get-in r [:anomaly :anomaly/type])))
          (is (= 500 (get-in r [:anomaly :anomaly/data :timeout-ms])))
          (is (< elapsed 10000) "returns soon after the deadline, not after the sleep")
          (is (wait-until-dead (parse-long (str/trim (slurp child-pid))) 3000)
              "the grandchild sleep is killed, not orphaned"))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} reparented-helper-is-killed-test
  (testing "a helper that outlives its parent while holding stdout is killed at
            the deadline, and no output reader is left blocked"
    (let [dir (fs/create-temp-dir {:prefix "shell-orphan-"})
          pid (str (fs/path dir "helper.pid"))]
      (try
        ;; The inner sh starts a helper that inherits stdout, records its pid
        ;; and exits, so the helper is reparented out of the tree. The outer
        ;; sh then hangs like a stalled git.
        (let [r      (shell/run-bounded
                      ["sh" "-c" (str "sh -c 'sleep 30 & echo $! > " pid "; sleep 0.5'; sleep 30")]
                      {:timeout-ms 2000})
              helper (parse-long (str/trim (slurp pid)))]
          ;; No cleanup signal: the pid read from the file may name another
          ;; process by now. A helper that survived ends with its sleep.
          (is (:timed-out? r))
          (is (true? (:readers-done? r)) "the stdout/stderr readers ended")
          (is (wait-until-dead helper 3000) "the reparented helper is killed"))
        (finally (fs/delete-tree dir))))))
