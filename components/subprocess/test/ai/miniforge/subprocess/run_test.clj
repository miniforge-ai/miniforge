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

(defn- ^{:stratum 0} elapsed-ms
  "Milliseconds `f` takes, with its result: [ms result]."
  [f]
  (let [start  (System/nanoTime)
        result (f)]
    [(quot (- (System/nanoTime) start) 1000000) result]))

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
    (let [dir (str (Files/createTempDirectory "run-test" (make-array FileAttribute 0)))]
      (is (thrown? NullPointerException
                   #_{:clj-kondo/ignore [:type-mismatch]}
                   (sut/run-bounded ["touch" "started"] {:dir dir})))
      (Thread/sleep (long settle-ms))
      (is (not (.exists (io/file dir "started")))))))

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
