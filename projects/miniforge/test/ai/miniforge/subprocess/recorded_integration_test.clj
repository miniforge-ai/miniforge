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
(ns ai.miniforge.subprocess.recorded-integration-test
  "A process is stopped by what was written down, also from another JVM once
   its own died; a command that JVM still held never runs. Every process
   signalled here was started by the test, or by a child of the test."
  (:require
   [ai.miniforge.subprocess.group-fixtures
    :refer [clean-up! grace-ms handles outliving-s printed-pids start!]]
   [ai.miniforge.subprocess.interface :as sut]
   [ai.miniforge.subprocess.recorded :as recorded]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Duration Instant)
   (java.util Date)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} alive? [pid]
  (boolean (some #(.isAlive ^ProcessHandle %) (handles [pid]))))

(defn- ^{:stratum 0} owner!
  "Start a JVM that runs a command in `dir`, held until its process is in
   `recorded.edn` there and the file `recorded` says so. The command leaves a
   child's pid in `child`, then `ran`. The record answers `answer`, a form."
  ^Process [dir answer]
  (let [file    #(str (io/file dir %))
        program `(do (require 'ai.miniforge.subprocess.interface)
                     (sut/run-bounded
                      ["sh" "-c" ~(format "sleep %d & echo $! > child; echo true > ran; wait" outliving-s)]
                      {:dir        ~(str dir)
                       :timeout-ms ~(* 1000 outliving-s)
                       :record!    (fn [recorded#]
                                     (spit ~(file "recorded.edn")
                                           (pr-str (update recorded# :start (fn [at#] (java.util.Date/from at#)))))
                                     (spit ~(file "recorded") "true")
                                     ~answer)}))]
    (-> (ProcessBuilder. [(str (io/file (System/getProperty "java.home") "bin" "java"))
                          "-cp" (System/getProperty "java.class.path") "clojure.main" "-e" (pr-str program)])
        .inheritIO .start)))

(defn- ^{:stratum 0} until
  "Spin until `done?` holds; true when it held within a minute, which a
   helper JVM may need to start on a busy machine."
  [done?]
  (let [patience-ms 60000
        deadline    (+ (System/currentTimeMillis) patience-ms)
        in-time?    (fn [_] (< (System/currentTimeMillis) deadline))]
    (boolean (some (fn [_] (or (done?) (Thread/onSpinWait))) (take-while in-time? (repeat nil))))))

(defn- ^{:stratum 0} with-tree
  "Call `f` with the record of a process of the test's own and its child's pid."
  [f]
  (let [process (start! ["sh" "-c" (format "sleep %d & echo $!; wait" outliving-s)])
        child   (first (printed-pids process 1))]
    (try
      (f (recorded/recorded process) child)
      (finally
        (clean-up! (handles [child (.pid process)]))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-dead-owner
  "Start an owner whose record answers `answer`, kill it once it left the
   file `sign`, and call `f` with a function that reads a file it left, nil
   when there is none. The owner and what it started are cleaned up."
  [answer sign f]
  (let [dir   (.toFile (Files/createTempDirectory "recorded-integration" (make-array FileAttribute 0)))
        owner (owner! dir answer)
        left  #(let [file (io/file dir %)] (when (.exists file) (edn/read-string (slurp file))))]
    (try
      (is (until #(left sign)) (str sign " never appeared"))
      (.waitFor (.destroyForcibly owner))
      (f left)
      (finally
        (clean-up! (handles (remove nil? [(:pid (left "recorded.edn")) (left "child")])))
        (.destroyForcibly owner)))))

(deftest ^{:stratum 1} test-a-recorded-process-is-stopped-with-what-it-started
  (with-tree
    (fn [{:keys [pid] :as recorded} child]
      (is (= {:stopped? true} (sut/stop-recorded! recorded grace-ms)))
      (is (= [false false] (mapv alive? [pid child])))
      (testing "and stopping it again finds nothing to do"
        (is (= {:stopped? true} (sut/stop-recorded! recorded grace-ms)))))))

(deftest ^{:stratum 1} test-another-process-with-the-same-pid-is-left-alone
  (with-tree
    (fn [{:keys [pid] :as recorded} _child]
      (let [stop! #(sut/stop-recorded! (update recorded :start %) grace-ms)]
        (is (= {:stopped? true} (stop! #(.minus ^Instant % (Duration/ofHours 1)))))
        (is (alive? pid))
        (testing "as is one that nobody can tell from it"
          (is (= {:stopped? false :refused :start-unknown} (stop! (constantly nil))))
          (is (alive? pid)))
        (testing "but a start time that a corrected clock moved by less than the margin is still its own"
          (is (= {:stopped? true} (stop! #(.plusMillis ^Instant % (dec sut/ownership-margin-ms)))))
          (is (not (alive? pid))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-held-command-never-runs-once-its-jvm-died
  (with-dead-owner '(deref (promise)) "recorded"
    (fn [left]
      (is (until #(not (alive? (:pid (left "recorded.edn"))))) "the held shell ends at the end of its stdin")
      (is (nil? (left "ran")) "and never became the command"))))

(deftest ^{:stratum 2} test-a-running-command-is-stopped-from-another-jvm
  (with-dead-owner true "ran"
    (fn [left]
      (let [{:keys [pid start] :as recorded} (left "recorded.edn")
            pids                             [pid (left "child")]]
        (is (= [true true] (mapv alive? pids)) "the command and its child outlive the JVM")
        (is (instance? Date start) "the start time, read back from the file")
        (is (= {:stopped? true} (sut/stop-recorded! recorded grace-ms)))
        (is (= [false false] (mapv alive? pids)))))))
