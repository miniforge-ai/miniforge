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
  "run-bounded against real child processes: each ending is data, and every
   ending but a clean exit leaves no child running."
  (:require
   [ai.miniforge.subprocess.interface :as sut]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ample-timeout-ms
  "A deadline a shell that prints two lines meets with room to spare."
  10000)

(def ^{:stratum 0} ^:private short-timeout-ms
  "A deadline the outliving command below cannot meet."
  300)

(def ^{:stratum 0} ^:private outliving-cmd
  "A command that outlives `short-timeout-ms` by far; the call must stop it
   instead of waiting it out."
  ["sleep" "600"])

(def ^{:stratum 0} ^:private stop-ceiling-ms
  "Upper bound on a timed-out call: the deadline plus both signal phases of
   the default grace, plus slack. Waiting out the outliving command would
   take minutes."
  10000)

(def ^{:stratum 0} ^:private small-limit-bytes
  "A capture limit the flooding command below passes at once."
  64)

(def ^{:stratum 0} ^:private settle-ms
  "How long a started `touch` would need, many times over, to leave its file."
  500)

(def ^{:stratum 0} ^:private poll-ms
  "How often a test polls for what a child did."
  20)

(def ^{:stratum 0} ^:private late-flood-cmd
  "A command that exits at once, leaving a worker that writes past
   `small-limit-bytes` a moment later: the limit is passed while the call
   waits on the streams, after the exit."
  ["sh" "-c" "(sleep 0.3; head -c 4096 /dev/zero) & exit 0"])

(defn- ^{:stratum 0} alive?
  [pid]
  (let [handle (ProcessHandle/of pid)]
    (and (.isPresent handle) (.isAlive ^ProcessHandle (.get handle)))))

(defn- ^{:stratum 0} written-pid
  "The pid a child wrote to FILE, once it has written all of it."
  [^java.io.File file]
  (when (.exists file)
    (some-> (slurp file) str/trim not-empty parse-long)))

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "run-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} elapsed-ms
  "Milliseconds `f` takes, with its result: [ms result]."
  [f]
  (let [start  (System/nanoTime)
        result (f)]
    [(quot (- (System/nanoTime) start) 1000000) result]))

(defn- ^{:stratum 0} eventually
  "Poll `f` every `every-ms` until it returns a truthy value or `within-ms`
   passes; its last value."
  [within-ms every-ms f]
  (loop [waited 0]
    (let [v (f)]
      (if (or v (>= waited within-ms))
        v
        (do (Thread/sleep (long every-ms)) (recur (+ waited every-ms)))))))

;------------------------------------------------------------------------------ Layer 1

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
    (let [dir (temp-dir)]
      (is (thrown? NullPointerException
                   #_{:clj-kondo/ignore [:type-mismatch]}
                   (sut/run-bounded ["touch" "started"] {:dir dir})))
      (Thread/sleep (long settle-ms))
      (is (not (.exists (io/file dir "started")))))))

(defn- ^{:stratum 1} interrupted-run
  "Run SCRIPT with sh in a temp dir on another thread, and interrupt that
   thread once the pid the script writes to ./ready satisfies `ready?`.
   Returns [result interrupt-flag-after-the-call pid]."
  [script ready?]
  (let [dir    (temp-dir)
        caller (promise)
        call   (future
                 (deliver caller (Thread/currentThread))
                 (let [result (sut/run-bounded ["sh" "-c" script] {:dir dir :timeout-ms ample-timeout-ms})]
                   [result (Thread/interrupted)]))
        pid    (eventually ample-timeout-ms poll-ms #(written-pid (io/file dir "ready")))]
    (eventually ample-timeout-ms poll-ms #(ready? pid))
    (.interrupt ^Thread @caller)
    (conj (deref call ample-timeout-ms [{:outcome ::hung} false]) pid)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-exited-command-reports-its-exit-and-both-streams
  (testing "given a command that writes to both streams and exits 3 → :exited with each"
    (let [result (run-in-tmp ["sh" "-c" "echo to-out; echo to-err >&2; exit 3"] {})]
      (is (= :exited (:outcome result)))
      (is (= 3 (:exit result)))
      (is (= "to-out" (str/trim (:out result))))
      (is (= "to-err" (str/trim (:err result)))))))

(deftest ^{:stratum 2} test-a-command-reading-stdin-sees-end-of-file
  (testing "given a command that reads its input → it ends instead of waiting out the deadline"
    (let [result (run-in-tmp ["cat"] {})]
      (is (= :exited (:outcome result)))
      (is (zero? (:exit result))))))

(deftest ^{:stratum 2} test-a-command-past-its-deadline-is-stopped
  (testing "given a command that outlives the deadline → :timed-out, without waiting it out"
    (let [[ms result] (elapsed-ms #(run-in-tmp outliving-cmd {:timeout-ms short-timeout-ms}))]
      (is (= :timed-out (:outcome result)))
      (is (not (contains? result :exit)))
      (is (< ms stop-ceiling-ms)))))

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

(deftest ^{:stratum 2} test-output-past-the-limit-is-overflowed-even-after-the-exit
  (testing "given output past :max-bytes after the process exited → :overflowed, not :exited"
    (is (= :overflowed (:outcome (run-in-tmp late-flood-cmd {:max-bytes small-limit-bytes}))))))

(deftest ^{:stratum 2} test-an-interrupt-while-the-process-runs-stops-it
  (testing "given the caller is interrupted while the child runs → :interrupted, flag kept, child stopped"
    (let [[result flag pid] (interrupted-run "echo started; echo $$ > ready; exec sleep 600" (constantly true))]
      (is (= :interrupted (:outcome result)))
      (is (str/includes? (:out result) "started"))
      (is (true? flag))
      (is (eventually ample-timeout-ms poll-ms #(not (alive? pid)))))))

(deftest ^{:stratum 2} test-an-interrupt-while-the-streams-drain-ends-the-call
  (testing "given the child exited but a worker holds its stdout → the interrupt still ends the call"
    (let [[result flag] (interrupted-run "sleep 2 & echo $$ > ready" #(not (alive? %)))]
      (is (= :interrupted (:outcome result)))
      (is (true? flag)))))
