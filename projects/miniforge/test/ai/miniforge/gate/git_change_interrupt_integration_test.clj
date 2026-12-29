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
(ns ai.miniforge.gate.git-change-interrupt-integration-test
  "Gates over real repositories when git-change/run cannot finish: a git
   held by a FIFO config ends at the deadline, and the lint and
   stale-references gates deny then instead of skipping; on an interrupted thread
   the no-secrets gate fails instead of passing, with the flag still set;
   and the scratch index (with git's lock on it) and base export a gate
   makes are removed after an interrupt. A cleanup command that does not
   end is stopped at its own bound. Project tests: they build repositories
   and wait out a deadline."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [deadlines head-of on-thread temp-git-repo without-blocking]]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.lint.base :as base]
            [ai.miniforge.gate.timeouts-config :as timeouts-config]
            [ai.miniforge.logging.interface :as log]
            [babashka.fs :as fs]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private short-deadline-ms
  "The deadline the FIFO test runs git under."
  500)

(def ^{:stratum 0} ^:private nanos-per-ms
  "Nanoseconds in a millisecond, to read a System/nanoTime span."
  1e6)

(def ^{:stratum 0} ^:private cleanup-bound-ms
  "The bound the hung cleanup runs under: long enough that the command
   starts and records its pid first on a loaded host."
  3000)

(def ^{:stratum 0} ^:private hung-seconds
  "How long the hung cleanup would run if nothing stopped it."
  60)

(def ^{:stratum 0} ^:private hung-script
  "POSIX sh: write this shell's pid to $1, then become a sleep of $2
   seconds, so the pid in $1 is the sleep's."
  "echo $$ > \"$1\" && exec sleep \"$2\"")

(defn- ^{:stratum 0} alive?
  "True when process PID is still running. It reads the process table and
   sends no signal."
  [pid]
  (let [^java.util.Optional found (java.lang.ProcessHandle/of (long pid))]
    (and (.isPresent found) (.isAlive ^java.lang.ProcessHandle (.get found)))))

(def ^{:stratum 0} ^:private plain-artifact
  "An artifact with nothing the no-secrets gate reports."
  {:code/files [{:path "a.py" :content "x = 1\n"}]})

(defn- ^{:stratum 0} release-fifo!
  "Let a git still waiting on FIFO (when the deadline did not end it)
   finish instead of staying blocked after the test: open FIFO read-write,
   which ends a wait to open it, put an empty regular file at its path for
   git's later opens, then close it, so that git's read gets end-of-file."
  [fifo]
  (with-open [_ (java.io.RandomAccessFile. ^String fifo "rw")]
    (fs/delete fifo)
    (fs/create-file fifo)))

(defn- ^{:stratum 0} scratch-indexes
  "The index files, and their lock files, a gate wrote into DIR's git dir
   and left there."
  [dir]
  (filterv #(re-find #"\.index(\.lock)?$" %) (map (comp str fs/file-name) (fs/list-dir (str dir "/.git")))))

(defn- ^{:stratum 0} interrupting-add
  "A stand-in for `git-change/run` that calls REAL, except that at the
   gate's `git add` into its index copy it first leaves git's lock file
   beside the copy, as a git killed there can, and interrupts the thread."
  [real]
  (fn [ctx argv & more]
    (when-let [index (and (some #{"add"} argv)
                          (some #(second (re-find #"^GIT_INDEX_FILE=(.+)" %)) argv))]
      (fs/create-file (str index ".lock"))
      (.interrupt (Thread/currentThread)))
    (apply real ctx argv more)))

(defn- ^{:stratum 0} interrupt-after-export
  "A body for `base/with-base-tree`: read EXPORT, then interrupt the
   thread, and return what was read."
  [export]
  (let [written @export]
    (.interrupt (Thread/currentThread))
    written))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-base-export-is-removed-after-an-interrupt
  (testing "given an interrupt while the lint gate uses the base tree → the export is still deleted"
    (let [dir (temp-git-repo {"a.clj" "(ns a)\n"})]
      (try
        (let [[export flag] (on-thread false #(base/with-base-tree {:execution/worktree-path dir} (head-of dir)
                                                interrupt-after-export))]
          (is (some? (:dir export)) "the export was written before the interrupt")
          (is (true? flag))
          (is (not (fs/exists? (:dir export)))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-a-git-held-by-a-fifo-config-ends-at-the-deadline
  (testing "given a git held by a FIFO config → nil at the deadline, after waiting for it"
    (let [dir    (temp-git-repo {"a.py" "x = 1\n"})
          config (str dir "/.git/config")]
      (try
        (fs/delete config)
        (shell/sh "mkfifo" config)
        (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms short-deadline-ms})]
          (let [started (System/nanoTime)
                out     (without-blocking config #(git-change/run {:execution/worktree-path dir}
                                                                  (git-change/git-argv "rev-parse" "HEAD")))
                ms      (/ (- (System/nanoTime) started) nanos-per-ms)]
            (when (some? out) (release-fifo! config))
            (is (nil? out) "nil at the deadline, not ::blocked past it")
            (is (<= short-deadline-ms ms) "it waited for the deadline")))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-a-hung-cleanup-ends-at-its-bound
  (testing "given a cleanup command that does not end → stopped at its bound, not waited out, logged as a cleanup failure, and no longer running"
    (let [dir              (str (fs/create-temp-dir))
          pid-file         (str dir "/pid")
          [logger entries] (log/collecting-logger)]
      (try
        (with-redefs [timeouts-config/timeouts (deadlines {:gate/cleanup-timeout-ms cleanup-bound-ms})]
          (let [started (System/nanoTime)
                out     (git-change/cleanup! {:execution/worktree-path dir :execution/logger logger}
                                             ["sh" "-c" hung-script "sh" pid-file (str hung-seconds)])
                ms      (/ (- (System/nanoTime) started) nanos-per-ms)]
            (is (nil? out))
            (is (<= cleanup-bound-ms ms) "it waited for the bound")
            (is (< ms (.toMillis java.util.concurrent.TimeUnit/SECONDS hung-seconds)) "it did not wait for the command")
            (is (= [:gate/cleanup-failed] (mapv :log/event @entries)))
            (is (not (alive? (parse-long (str/trim (slurp pid-file))))))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-lint-and-stale-references-deny-on-a-fifo-config
  (testing "given a git held by a FIFO config → lint and stale-references deny, marked unfinished, instead of skipping"
    (let [dir    (temp-git-repo {"a.py" "x = 1\n"})
          config (str dir "/.git/config")
          ctx    {:execution/worktree-path dir}]
      (try
        (fs/delete config)
        (shell/sh "mkfifo" config)
        (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms short-deadline-ms})]
          (let [lint  (without-blocking config #(gate/check-gate :lint {:code/base-refs ["HEAD"]} ctx))
                stale (without-blocking config #(gate/check-gate :stale-references plain-artifact ctx))]
            (is (= [:lint-git-unfinished] (mapv :type (:errors lint))))
            (is (= [:stale-references-git-unfinished] (mapv :type (:errors stale))))
            (is (every? :check/unfinished (concat (:errors lint) (:errors stale))))))
        (finally
          (release-fifo! config)
          (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-an-interrupted-gate-fails
  (testing "given an interrupted thread → every git step reads as nil, so the gate denies as unfinished instead of passing"
    (let [dir (temp-git-repo {"a.py" "x = 1\n"})]
      (try
        (let [[result flag] (on-thread true #(gate/check-gate :no-secrets plain-artifact
                                                              {:execution/worktree-path dir}))]
          (is (false? (:passed? result)))
          (is (= [:no-secrets-git-unfinished] (mapv :type (:errors result))))
          (is (string? (-> result :errors first :check/unfinished)))
          (is (true? flag)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-the-scratch-index-is-removed-after-an-interrupt
  (testing "given an interrupt as no-secrets stages its index copy, with git's lock left beside it → both are removed"
    (let [dir (temp-git-repo {"a.py" "x = 1\n"})]
      (try
        (let [[result flag] (with-redefs [git-change/run (interrupting-add git-change/run)]
                              (on-thread false #(gate/check-gate :no-secrets plain-artifact
                                                                 {:execution/worktree-path dir})))]
          (is (false? (:passed? result)))
          (is (true? flag))
          (is (= [] (scratch-indexes dir))))
        (finally (fs/delete-tree dir))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
