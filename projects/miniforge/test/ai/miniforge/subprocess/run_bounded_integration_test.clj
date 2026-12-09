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
(ns ai.miniforge.subprocess.run-bounded-integration-test
  "run-bounded scenarios that take real time: a deadline that must pass, a
   stop that must wait out a grace period, a worker that outlives the
   process, and streams the JDK holds past the exit. The fast scenarios
   live in the component's run-test."
  (:require
   [ai.miniforge.subprocess.capture :as capture]
   [ai.miniforge.subprocess.interface :as sut]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io FilterInputStream InputStream)
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ample-timeout-ms
  "A deadline far past what a command here that is meant to finish needs."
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
  "A capture limit each flooding command below passes with its first write."
  64)

(def ^{:stratum 0} ^:private lingering-worker-cmd
  "A shell that starts a worker holding both streams, then prints and
   exits 200 ms later, once the call is surely reading them. The worker
   writes its pid to ./ready, and 1 s in writes past `small-limit-bytes`."
  ["sh" "-c" "sh -c 'echo $$ > ready; sleep 1; head -c 4096 /dev/zero; exec sleep 600' & sleep 0.2; echo done"])

(def ^{:stratum 0} ^:private stubborn-flood-cmd
  "A shell that dies on SIGTERM, with a worker that ignores it: the worker
   writes its pid to ./ready, writes past `small-limit-bytes`, then holds
   both streams open. The stop the overflow begins kills the shell at once
   and waits out `stubborn-grace-ms` on the worker before SIGKILL; once
   the shell is dead, the worker can no longer be listed as its descendant."
  ["sh" "-c" "(trap '' TERM; exec sh -c 'echo $$ > ready; head -c 4096 /dev/zero; exec sleep 600') & wait"])

(def ^{:stratum 0} ^:private stubborn-grace-ms
  "The grace the stubborn worker above is given per signal: past
   `stubborn-timeout-ms`, so the call's deadline comes while the overflow's
   stop is still waiting on the worker."
  2000)

(def ^{:stratum 0} ^:private stubborn-timeout-ms
  "A deadline the stubborn worker above passes its limit well within, but
   that ends before `stubborn-grace-ms`."
  1000)

(def ^{:stratum 0} ^:private exiting-cmd
  "A command that exits at once, leaving its streams to whoever holds them."
  ["true"])

(def ^{:stratum 0} ^:private held-grace-ms
  "The grace a call whose streams are held gets past its deadline: short,
   since the process has already exited."
  100)

(def ^{:stratum 0} ^:private held-ceiling-ms
  "Upper bound on a call whose streams are held: `short-timeout-ms` plus
   `held-grace-ms`, plus slack. A call that waits on the hold does not
   return until it is released."
  3000)

(defn- ^{:stratum 0} held-stream
  "`stream` behind a stand-in for the JDK's process reaper, which holds a
   process's stream while it reads what is left in the pipe at the exit,
   for as long as a worker keeps the pipe full: every call waits until
   `released` is delivered."
  ^InputStream [^InputStream stream released]
  (proxy [FilterInputStream] [stream]
    (available [] @released (.available stream))
    (read
      ([] @released (.read stream))
      ([b] @released (.read stream ^bytes b))
      ([b off len] @released (.read stream ^bytes b (int off) (int len))))
    (close [] @released (.close stream))))

(defn- ^{:stratum 0} alive?
  [pid]
  (let [handle (ProcessHandle/of pid)]
    (and (.isPresent handle) (.isAlive ^ProcessHandle (.get handle)))))

(defn- ^{:stratum 0} kill-pid!
  "SIGKILL `pid` when it is still running, so a failed test leaves nothing."
  [pid]
  (some-> pid (ProcessHandle/of) (.orElse nil) (.destroyForcibly)))

(defn- ^{:stratum 0} written-pid
  "The pid a child wrote to FILE, once it has written all of it."
  [^java.io.File file]
  (when (.exists file)
    (some-> (slurp file) str/trim not-empty parse-long)))

(defn- ^{:stratum 0} capture-reads
  "How many threads are waiting inside a read of a capture drain."
  []
  (count (filter (fn [frames]
                   (and (some #(= "readBytes" (.getMethodName ^StackTraceElement %)) frames)
                        (some #(str/starts-with? (.getClassName ^StackTraceElement %) "ai.miniforge.subprocess.capture")
                              frames)))
                 (vals (Thread/getAllStackTraces)))))

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "run-bounded-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} elapsed-ms
  "Milliseconds `f` takes, with its result: [ms result]."
  [f]
  (let [start  (System/nanoTime)
        result (f)]
    [(quot (- (System/nanoTime) start) 1000000) result]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} held-run
  "run-bounded `argv` with `opts` while every stream it drains is a
   `held-stream` until `released`: the call's result, or ::held when it is
   still waiting at `held-ceiling-ms`."
  [argv opts released]
  (let [drain capture/drain-until-exit]
    (with-redefs [capture/drain-until-exit
                  (fn [stream exited? limits] (drain (held-stream stream released) exited? limits))]
      (deref (future (sut/run-bounded argv opts)) held-ceiling-ms ::held))))

(defn- ^{:stratum 1} run-in-tmp
  "run-bounded `argv` in the temp directory with `opts` over defaults."
  [argv opts]
  (sut/run-bounded argv (merge {:dir (System/getProperty "java.io.tmpdir")
                                :timeout-ms ample-timeout-ms}
                               opts)))

(deftest ^{:stratum 1} test-an-overflow-stop-is-waited-out-past-the-deadline
  (testing "given a worker past :max-bytes that ignores SIGTERM, and a deadline inside the grace → the call returns once it is dead"
    (let [dir    (temp-dir)
          result (sut/run-bounded stubborn-flood-cmd {:dir        dir
                                                      :timeout-ms stubborn-timeout-ms
                                                      :max-bytes  small-limit-bytes
                                                      :grace-ms   stubborn-grace-ms})
          pid    (written-pid (io/file dir "ready"))]
      (try
        (is (= :overflowed (:outcome result)))
        (is (some? pid))
        (is (not (some-> pid alive?)))
        (finally (kill-pid! pid))))))

(deftest ^{:stratum 1} test-a-worker-that-outlives-the-process-holds-nothing
  (testing "given a worker left holding the streams, writing past :max-bytes later → :exited, no read left waiting"
    (let [dir    (temp-dir)
          before (capture-reads)
          result (sut/run-bounded lingering-worker-cmd {:dir        dir
                                                        :timeout-ms ample-timeout-ms
                                                        :max-bytes  small-limit-bytes})
          pid    (written-pid (io/file dir "ready"))]
      (try
        (is (= :exited (:outcome result)))
        (is (= "done\n" (:out result)))
        (is (= before (capture-reads)))
        (finally (kill-pid! pid))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-command-past-its-deadline-is-stopped
  (testing "given a command that outlives the deadline → :timed-out, without waiting it out"
    (let [[ms result] (elapsed-ms #(run-in-tmp outliving-cmd {:timeout-ms short-timeout-ms}))]
      (is (= :timed-out (:outcome result)))
      (is (not (contains? result :exit)))
      (is (< ms stop-ceiling-ms)))))

(deftest ^{:stratum 2} test-streams-held-past-the-exit-do-not-hold-the-call
  (testing "given a process that exited with its streams still held → :timed-out within the deadline and grace"
    (let [released (promise)]
      (try
        (let [result (held-run exiting-cmd
                               {:dir        (System/getProperty "java.io.tmpdir")
                                :timeout-ms short-timeout-ms
                                :grace-ms   held-grace-ms}
                               released)]
          (is (not= ::held result))
          (is (= :timed-out (:outcome result))))
        (finally (deliver released true))))))
