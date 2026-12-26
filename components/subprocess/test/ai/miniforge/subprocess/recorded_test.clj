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
(ns ai.miniforge.subprocess.recorded-test
  "A command that runs only once its process is written down, and the stop
   of a process by what was written down. Every process that is signalled
   here is a child that the test started."
  (:require
   [ai.miniforge.subprocess.group-fixtures :refer [clean-up! grace-ms handles printed-pids start!]]
   [ai.miniforge.subprocess.interface :as sut]
   [ai.miniforge.subprocess.recorded :as recorded]
   [ai.miniforge.subprocess.termination :as termination]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)
   (java.util Date)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ample-timeout-ms
  "A deadline far past what a command here needs."
  10000)

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "recorded-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} alive? [{:keys [pid]}]
  (boolean (some #(.isAlive ^ProcessHandle %) (handles [pid]))))

(defn- ^{:stratum 0} with-tree
  "Call `f` with what names a process of the test's own, and the pid of the
   one that it started."
  [f]
  (let [process (start! ["sh" "-c" "sleep 600 & echo $!; wait"])
        child   (first (printed-pids process 1))]
    (try
      (f (recorded/recorded process) child)
      (finally
        (clean-up! (handles [child (.pid process)]))))))

(deftest ^{:stratum 0} test-start-times-read-back-as-dates-compare-as-instants
  (let [start (Instant/now)
        date  #(Date/from (.plusMillis start (long %)))]
    (is (= [true true false]
           [(recorded/same-start? (date 0) start)
            (recorded/same-start? start (date sut/ownership-margin-ms))
            (recorded/same-start? (date (inc sut/ownership-margin-ms)) start)]))))

(deftest ^{:stratum 0} test-who-is-never-looked-for
  (let [now (Instant/now)]
    (is (= [:not-a-child :not-a-child :not-a-child :not-a-child :own-process :start-unknown nil]
           (mapv #(recorded/refusal % 100)
                 [{:pid nil :start now} {:pid -7 :start now} {:pid 0 :start now} {:pid 1 :start now}
                  {:pid 100 :start now} {:pid 101 :start nil} {:pid 101 :start now}])))))

(deftest ^{:stratum 0} test-a-stop-that-leaves-something-running-says-so
  (let [stop-tree! termination/stop-tree!]
    (with-redefs [termination/stop-tree! (fn [process grace-ms] (stop-tree! process grace-ms) false)]
      (is (= {:outcome :timed-out :left-running? true}
             (dissoc (sut/run-bounded ["sleep" "600"] {:timeout-ms 1}) :out :err))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ending-first
  "`stop-tree!` that lets `process` end by itself first, as a slow stop would:
   a released command runs to its end, a held one ends at the end of its stdin."
  [stop-tree!]
  (fn [^Process process grace-ms]
    (let [interrupted (Thread/interrupted)]
      (.close (.getOutputStream process))
      (.waitFor process ample-timeout-ms TimeUnit/MILLISECONDS)
      (when interrupted (.interrupt (Thread/currentThread)))
      (stop-tree! process grace-ms))))

(defn- ^{:stratum 1} run-in
  "Run a shell script that leaves the file `ran` in `dir`, within `timeout-ms`
   (default: ample)."
  ([dir record!] (run-in dir record! ample-timeout-ms))
  ([dir record! timeout-ms]
   (sut/run-bounded ["sh" "-c" "echo \"$1\"; touch ran" "script" "two words"]
                    {:dir dir :timeout-ms timeout-ms :grace-ms grace-ms :record! record!})))

(deftest ^{:stratum 1} test-a-recorded-process-is-stopped-with-what-it-started
  (with-tree
    (fn [recorded child]
      (is (= {:stopped? true} (sut/stop-recorded! recorded grace-ms)))
      (is (= [false false] (mapv alive? [recorded {:pid child}])))
      (testing "and stopping it again finds nothing to do"
        (is (= {:stopped? true} (sut/stop-recorded! recorded grace-ms)))))))

(deftest ^{:stratum 1} test-another-process-with-the-same-pid-is-left-alone
  (with-tree
    (fn [recorded _child]
      (is (= {:stopped? true} (sut/stop-recorded! (update recorded :start #(.minusSeconds ^Instant % 3600)) grace-ms)))
      (is (alive? recorded))
      (testing "as is one that nobody can tell from it"
        (is (= {:stopped? false :refused :start-unknown}
               (sut/stop-recorded! (assoc recorded :start nil) grace-ms)))
        (is (alive? recorded)))
      (testing "but a start time that a corrected clock moved a little is still its own"
        (is (= {:stopped? true} (sut/stop-recorded! (update recorded :start #(.plusMillis ^Instant % 1500)) grace-ms)))
        (is (not (alive? recorded)))))))

(deftest ^{:stratum 1} test-a-record-read-back-from-edn-still-stops-its-process
  (with-tree
    (fn [recorded child]
      (let [read-back (edn/read-string (pr-str (update recorded :start #(Date/from ^Instant %))))]
        (is (instance? Date (:start read-back)))
        (is (= {:stopped? true} (sut/stop-recorded! read-back grace-ms)))
        (is (= [false false] (mapv alive? [recorded {:pid child}])))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-command-waits-until-its-process-is-recorded
  (let [dir  (temp-dir)
        ran  (io/file dir "ran")
        seen (atom nil)]
    (is (= {:outcome :exited :exit 0 :out "two words\n" :err ""}
           (run-in dir (fn [process]
                         (reset! seen (assoc process :alive? (alive? process) :ran? (.exists ran)))
                         true))))
    (is (= {:alive? true :ran? false} (select-keys @seen [:alive? :ran?])))
    (is (inst? (:start @seen)))
    (is (.exists ran))
    (testing "and one that is not there exits as a shell says it"
      (is (= [:exited 127]
             ((juxt :outcome :exit) (sut/run-bounded ["miniforge-no-such-program"]
                                                     {:timeout-ms ample-timeout-ms :record! (constantly true)})))))))

(deftest ^{:stratum 2} test-a-command-that-was-not-recorded-never-runs
  (let [dir     (temp-dir)
        process (atom nil)
        refuse! (fn [answer] (fn [recorded] (reset! process recorded) (answer)))]
    (is (= {:outcome :not-recorded} (run-in dir (refuse! (constantly {:anomaly/type :unavailable})))))
    (is (not (alive? @process)))
    (testing "also when the record throws"
      (is (thrown-with-msg? Exception #"disk full" (run-in dir (refuse! #(throw (ex-info "disk full" {}))))))
      (is (not (alive? @process))))
    (testing "and a stop that leaves the held shell running says so"
      (let [stop-tree! termination/stop-tree!]
        (with-redefs [termination/stop-tree! (fn [process grace-ms] (stop-tree! process grace-ms) false)]
          (is (= {:outcome :not-recorded :left-running? true} (run-in dir (constantly false)))))))
    (is (not (.exists (io/file dir "ran"))))))

(deftest ^{:stratum 2} test-a-command-recorded-too-late-never-runs
  (let [dir (temp-dir)]
    (with-redefs [termination/stop-tree! (ending-first termination/stop-tree!)]
      (testing "after its deadline"
        (is (= {:outcome :timed-out :out "" :err ""} (run-in dir (fn [_] (Thread/sleep 2) true) 1))))
      (testing "or once the calling thread was interrupted, which stays so"
        ;; Read before any `is`: reporting a result clears the interrupt.
        (let [ended        (run-in dir (fn [_] (.interrupt (Thread/currentThread)) true))
              interrupted? (Thread/interrupted)]
          (is (= {:outcome :interrupted :out "" :err ""} ended))
          (is interrupted?))))
    (is (not (.exists (io/file dir "ran"))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.subprocess.recorded-test)
  :leave-this-here)
