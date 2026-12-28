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
  "A command that runs only once its process is written down. The stops by
   what was written down are in the project's recorded-integration-test.
   Every process that is signalled here is a child that the test started."
  (:require
   [ai.miniforge.subprocess.group-fixtures :refer [grace-ms handles outliving-s]]
   [ai.miniforge.subprocess.interface :as sut]
   [ai.miniforge.subprocess.recorded :as recorded]
   [ai.miniforge.subprocess.termination :as termination]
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

(def ^{:stratum 0} ^:private not-found-exit
  "The exit status of a shell that cannot find the command it is to run."
  127)

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "recorded-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} alive? [{:keys [pid]}]
  (boolean (some #(.isAlive ^ProcessHandle %) (handles [pid]))))

(defn- ^{:stratum 0} stop-and-say-left! [stop-tree! process grace-ms]
  (stop-tree! process grace-ms)
  false)

(deftest ^{:stratum 0} test-start-times-read-back-as-dates-compare-as-instants
  (let [start (Instant/now)
        date  #(Date/from (.plusMillis start (long %)))]
    (is (= [true true false]
           [(recorded/same-start? (date 0) start)
            (recorded/same-start? start (date sut/ownership-margin-ms))
            (recorded/same-start? (date (inc sut/ownership-margin-ms)) start)]))))

(deftest ^{:stratum 0} test-who-is-never-looked-for
  (let [now (Instant/now)
        own 100]
    (is (= [:not-a-child :not-a-child :not-a-child :not-a-child :own-process :start-unknown nil]
           (mapv #(recorded/refusal % own)
                 [{:pid nil :start now} {:pid -1 :start now} {:pid 0 :start now} {:pid 1 :start now}
                  {:pid own :start now} {:pid (inc own) :start nil} {:pid (inc own) :start now}])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-stop-that-leaves-something-running-says-so
  (with-redefs [termination/stop-tree! (partial stop-and-say-left! termination/stop-tree!)]
    (is (= {:outcome :timed-out :left-running? true}
           (dissoc (sut/run-bounded ["sleep" (str outliving-s)] {:timeout-ms 0}) :out :err)))))

(defn- ^{:stratum 1} stop-after-its-end!
  "`stop-tree!` once `process` ended by itself, as after a slow stop: a
   released command runs to its end, a held one ends at the end of its stdin."
  [stop-tree! ^Process process grace-ms]
  (let [interrupted (Thread/interrupted)]
    (.close (.getOutputStream process))
    (.waitFor process ample-timeout-ms TimeUnit/MILLISECONDS)
    (when interrupted (.interrupt (Thread/currentThread)))
    (stop-tree! process grace-ms)))

(defn- ^{:stratum 1} note! [seen dir process]
  (reset! seen (assoc process :alive? (alive? process) :ran? (.exists (io/file dir "ran"))))
  true)

(defn- ^{:stratum 1} run-in
  "Run a shell script that leaves the file `ran` in `dir`, within `timeout-ms`."
  ([dir record!] (run-in dir record! ample-timeout-ms))
  ([dir record! timeout-ms]
   (sut/run-bounded ["sh" "-c" "echo \"$1\"; touch ran" "script" "two words"]
                    {:dir dir :timeout-ms timeout-ms :grace-ms grace-ms :record! record!})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-command-waits-until-its-process-is-recorded
  (let [dir  (temp-dir)
        seen (atom nil)]
    (is (= {:outcome :exited :exit 0 :out "two words\n" :err ""} (run-in dir (partial note! seen dir))))
    (is (= {:alive? true :ran? false} (select-keys @seen [:alive? :ran?])))
    (is (inst? (:start @seen)))
    (is (.exists (io/file dir "ran")))
    (testing "and one that is not there exits as a shell says it"
      (is (= [:exited not-found-exit]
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
      (with-redefs [termination/stop-tree! (partial stop-and-say-left! termination/stop-tree!)]
        (is (= {:outcome :not-recorded :left-running? true} (run-in dir (constantly false))))))
    (is (not (.exists (io/file dir "ran"))))))

(deftest ^{:stratum 2} test-a-command-recorded-too-late-never-runs
  (let [dir (temp-dir)]
    (with-redefs [termination/stop-tree! (partial stop-after-its-end! termination/stop-tree!)]
      (testing "after its deadline"
        (is (= {:outcome :timed-out :out "" :err ""} (run-in dir (constantly true) 0))))
      (testing "or once the calling thread was interrupted, which stays so"
        ;; Read before any `is`: reporting a result clears the interrupt.
        (let [ended        (run-in dir (fn [_] (.interrupt (Thread/currentThread)) true))
              interrupted? (Thread/interrupted)]
          (is (= {:outcome :interrupted :out "" :err ""} ended))
          (is interrupted?))))
    (is (not (.exists (io/file dir "ran"))))))
