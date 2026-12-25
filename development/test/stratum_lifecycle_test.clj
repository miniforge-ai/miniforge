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
(ns stratum-lifecycle-test
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [stratum.lifecycle :as lifecycle])
  (:import [java.lang ProcessHandle]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fixture
  "The parent task starts a second Babashka instance so shutdown must reap both."
  "development/test/fixtures/stratum")

(def ^{:stratum 0} startup-ms
  "Bound the native process handshake even on busy CI machines."
  10000)

(defn- ^{:stratum 0} child-id [process]
  (with-open [reader (io/reader (:out process))]
    (parse-long (.readLine ^java.io.BufferedReader reader))))

(defn- ^{:stratum 0} stop-processes! [mode process]
  (let [minimum-ms 1
        wait-for-exit #(lifecycle/execute! {} [:fixture])]
    (with-redefs [p/process (constantly process)]
      (case mode
        :deadline (lifecycle/within! minimum-ms wait-for-exit)
        :shutdown (lifecycle/with-worker! wait-for-exit (constantly nil))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-deadline-and-shutdown-reap-a-running-tool
  (doseq [mode [:deadline :shutdown]]
    (testing (str "given an active parser → " mode " reaps its whole process tree")
      (let [process (p/process {:dir fixture} (str (fs/which "bb")) "parent")
            parent (.pid ^Process (:proc process))]
        (try
          (let [child (deref (future (child-id process)) startup-ms nil)]
            (is (some? child))
            (stop-processes! mode process)
            (doseq [pid [parent child]]
              (is (not (.isPresent (ProcessHandle/of pid))))))
          (finally (p/destroy-tree process)))))))
