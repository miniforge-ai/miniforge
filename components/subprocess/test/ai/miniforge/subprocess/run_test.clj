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
(ns ai.miniforge.subprocess.run-test
  "run-bounded against real child processes, in the scenarios that end
   within milliseconds: each ending is data, and every ending but a clean
   exit leaves no child running. Scenarios that wait out a deadline or a
   grace period are in the miniforge project's
   run-bounded-integration-test."
  (:require
   [ai.miniforge.subprocess.interface :as sut]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ample-timeout-ms
  "A deadline far past what a command here that is meant to finish needs."
  10000)

(def ^{:stratum 0} ^:private small-limit-bytes
  "A capture limit `yes` passes at once."
  64)

(def ^{:stratum 0} ^:private marker-seconds
  "A `sleep` length no other child of this JVM runs: a live child with
   this argument was started by the test that names it."
  "6011")

(defn- ^{:stratum 0} alive?
  [pid]
  (let [handle (ProcessHandle/of pid)]
    (and (.isPresent handle) (.isAlive ^ProcessHandle (.get handle)))))

(defn- ^{:stratum 0} written-pid
  "The pid a child wrote to FILE, once it has written all of it."
  [^java.io.File file]
  (when (.exists file)
    (some-> (slurp file) str/trim not-empty parse-long)))

(defn- ^{:stratum 0} env-entry
  "[name value] of one `NAME=value` entry that `env -0` printed."
  [entry]
  (str/split entry #"=" 2))

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "run-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} children-running
  "Live children of this JVM with `arg` among their arguments."
  [arg]
  (filterv #(some #{arg} (.orElse (.arguments (.info ^ProcessHandle %)) nil))
           (iterator-seq (.iterator (.children (ProcessHandle/current))))))

(def ^{:stratum 0} ^:private left-worker-script
  "A shell that starts a worker holding its stdout, writes the worker's
   pid to ./worker, prints, and exits."
  "sleep 600 & echo $! > worker; echo done")

(defn- ^{:stratum 0} kill-pid!
  "SIGKILL `pid` when it is still running, so a test leaves nothing."
  [pid]
  (some-> pid (ProcessHandle/of) (.orElse nil) (.destroyForcibly)))

(defn- ^{:stratum 0} eventually
  "Spin until `f` returns a truthy value or `within-ms` passes; its last
   value."
  [within-ms f]
  (let [until (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS within-ms))]
    (loop []
      (let [v (f)]
        (if (or v (pos? (- (System/nanoTime) until)))
          v
          (do (Thread/onSpinWait) (recur)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} printed-env
  "The environment `env -0`, run here, printed, as a map."
  [out]
  (into {} (map env-entry) (remove str/blank? (str/split out #"\u0000"))))

(defn- ^{:stratum 1} run-in-tmp
  "run-bounded `argv` in the temp directory with `opts` over defaults."
  [argv opts]
  (sut/run-bounded argv (merge {:dir (System/getProperty "java.io.tmpdir")
                                :timeout-ms ample-timeout-ms}
                               opts)))

(deftest ^{:stratum 1} test-without-a-dir-the-command-runs-here
  (testing "given no :dir → it runs in this process's directory"
    (let [result (sut/run-bounded ["pwd"] {:timeout-ms ample-timeout-ms})]
      (is (= :exited (:outcome result)))
      (is (= (.getCanonicalPath (io/file (System/getProperty "user.dir")))
             (str/trim (:out result)))))))

(deftest ^{:stratum 1} test-a-call-without-a-deadline-starts-nothing
  (testing "given no :timeout-ms → it throws before a process exists to leave running"
    (is (thrown? NullPointerException
                 #_{:clj-kondo/ignore [:type-mismatch]}
                 (sut/run-bounded ["sleep" marker-seconds] {})))
    (let [left (children-running marker-seconds)]
      (run! #(.destroyForcibly ^ProcessHandle %) left)
      (is (empty? left)))))

(defn- ^{:stratum 1} interrupted-run
  "Run SCRIPT with sh in a temp dir on another thread, and interrupt that
   thread once the script has written its pid to ./ready. Returns [result
   interrupt-flag-after-the-call pid]."
  [script]
  (let [dir    (temp-dir)
        caller (promise)
        call   (future
                 (deliver caller (Thread/currentThread))
                 (let [result (sut/run-bounded ["sh" "-c" script] {:dir dir :timeout-ms ample-timeout-ms})]
                   [result (Thread/interrupted)]))
        pid    (eventually ample-timeout-ms #(written-pid (io/file dir "ready")))]
    (.interrupt ^Thread @caller)
    (conj (deref call ample-timeout-ms [{:outcome ::hung} false]) pid)))

(deftest ^{:stratum 1} test-a-worker-left-behind-does-not-hold-the-call
  (testing "given the process exits while a worker it left holds stdout → :exited with what the process wrote"
    (let [dir    (temp-dir)
          result (sut/run-bounded ["sh" "-c" left-worker-script] {:dir dir :timeout-ms ample-timeout-ms})
          pid    (written-pid (io/file dir "worker"))]
      (try
        (is (= :exited (:outcome result)))
        (is (= "done\n" (:out result)))
        (finally (kill-pid! pid))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-exited-command-reports-its-exit-and-both-streams
  (testing "given a command that writes to both streams and exits 3 → :exited with each"
    (let [result (run-in-tmp ["sh" "-c" "echo to-out; echo to-err >&2; exit 3"] {})]
      (is (= :exited (:outcome result)))
      (is (= 3 (:exit result)))
      (is (= "to-out" (str/trim (:out result))))
      (is (= "to-err" (str/trim (:err result)))))))

(deftest ^{:stratum 2} test-without-env-the-command-inherits-this-process-environment
  (testing "given no :env → the child's environment is this process's, entry for entry"
    (let [result (run-in-tmp ["env" "-0"] {})]
      (is (= :exited (:outcome result)))
      (is (= (into {} (System/getenv)) (printed-env (:out result)))))))

(deftest ^{:stratum 2} test-env-is-the-whole-environment-of-the-command
  (testing "given :env → the child's environment is that map alone, keys by name and values by str"
    (let [result (run-in-tmp ["env" "-0"] {:env {"MINIFORGE_RUN_TEST" "one" :MINIFORGE_RUN_COUNT 2}})]
      (is (= :exited (:outcome result)))
      (is (= {"MINIFORGE_RUN_TEST" "one" "MINIFORGE_RUN_COUNT" "2"} (printed-env (:out result)))))))

(deftest ^{:stratum 2} test-a-held-command-runs-in-the-given-environment
  (testing "given :env and :record! → the command has that map, beside what the shell that held it adds"
    (let [result (run-in-tmp ["/usr/bin/env" "-0"] {:env {"MINIFORGE_RUN_TEST" "one"} :record! (constantly true)})]
      (is (= :exited (:outcome result)))
      (is (= {"MINIFORGE_RUN_TEST" "one"} (dissoc (printed-env (:out result)) "PWD" "SHLVL" "OLDPWD" "_"))))))

(deftest ^{:stratum 2} test-a-command-reading-stdin-sees-end-of-file
  (testing "given a command that reads its input → it ends instead of waiting out the deadline"
    (let [result (run-in-tmp ["cat"] {})]
      (is (= :exited (:outcome result)))
      (is (zero? (:exit result))))))

(deftest ^{:stratum 2} test-a-command-past-the-capture-limit-is-stopped
  (testing "given a command that floods stdout past :max-bytes → :overflowed, the head kept"
    (let [result (run-in-tmp ["yes"] {:max-bytes small-limit-bytes})]
      (is (= :overflowed (:outcome result)))
      (is (str/starts-with? (:out result) "y\ny\n")))))

(deftest ^{:stratum 2} test-a-command-that-cannot-start-is-data
  (testing "given no such program → :not-started, nothing thrown"
    (is (= {:outcome :not-started}
           (run-in-tmp ["miniforge-no-such-program-for-run-test"] {}))))
  (testing "given no such directory → :not-started"
    (is (= {:outcome :not-started}
           (run-in-tmp ["true"] {:dir "/miniforge-no-such-dir-for-run-test"})))))

(deftest ^{:stratum 2} test-an-interrupt-while-the-process-runs-stops-it
  (testing "given the caller is interrupted while the child runs → :interrupted, flag kept, child stopped"
    (let [[result flag pid] (interrupted-run "echo started; echo $$ > ready; exec sleep 600")]
      (is (= :interrupted (:outcome result)))
      (is (str/includes? (:out result) "started"))
      (is (true? flag))
      (is (not (alive? pid))))))
