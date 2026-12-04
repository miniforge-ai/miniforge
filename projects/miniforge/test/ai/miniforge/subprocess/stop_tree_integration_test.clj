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
(ns ai.miniforge.subprocess.stop-tree-integration-test
  "`subprocess/stop-tree!` against real process trees: one that ignores
   SIGTERM is killed, one that obeys it stops within the grace period, and
   an interrupt on the calling thread is kept without cutting the waits."
  (:require
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} grace-ms
  "Short enough to keep the test fast, long enough for `sleep` to die on SIGTERM."
  500)

(def ^{:stratum 0} stubborn-tree
  "A shell that ignores SIGTERM, with a child `sleep` that inherits the
   ignore; it prints once the child exists, so the test never polls."
  "trap '' TERM; sleep 60 & echo started; wait")

(def ^{:stratum 0} obedient-parent
  "A shell that dies on SIGTERM, with a child `sleep` that ignores it."
  "(trap '' TERM; exec sleep 60) & echo started; wait")

(defn- ^{:stratum 0} started!
  "Start `argv` and block until it prints its first line."
  ^Process [argv]
  (let [process (.start (ProcessBuilder. ^java.util.List argv))]
    (.readLine (io/reader (.getInputStream process)))
    process))

(defn- ^{:stratum 0} tree-of [^Process process]
  (conj (vec (.toArray (.descendants process))) (.toHandle process)))

(defn- ^{:stratum 0} alive [handles] (filterv #(.isAlive ^ProcessHandle %) handles))

(defn- ^{:stratum 0} kill! [handles]
  (doseq [^ProcessHandle handle handles] (.destroyForcibly handle)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-tree-ignoring-sigterm-is-killed
  (let [process (started! ["sh" "-c" stubborn-tree])
        tree (tree-of process)]
    (try
      (testing "given a shell and child that ignore SIGTERM → SIGKILL after the grace period, none left"
        (is (< 1 (count tree)))
        (is (true? (subprocess/stop-tree! process grace-ms)))
        (is (empty? (alive tree))))
      (finally (kill! tree)))))

(deftest ^{:stratum 1} test-a-child-outliving-its-obedient-parent-is-killed-and-awaited
  (let [process (started! ["sh" "-c" obedient-parent])
        tree (tree-of process)
        stopped? (subprocess/stop-tree! process grace-ms)
        left (alive tree)]
    (try
      (testing "given the parent exits on SIGTERM but its child ignores it → SIGKILL, and the child's exit is awaited"
        (is (< 1 (count tree)))
        (is (true? stopped?))
        (is (empty? left)))
      (finally (kill! tree)))))

(deftest ^{:stratum 1} test-a-process-obeying-sigterm-stops-within-the-grace-period
  (let [process (started! ["sh" "-c" "echo started; exec sleep 60"])
        started (System/nanoTime)]
    (try
      (is (true? (subprocess/stop-tree! process grace-ms)))
      (is (= 143 (.exitValue process)) "128 + SIGTERM: stopped by the polite signal, not SIGKILL")
      (is (< (- (System/nanoTime) started) (* 1000000 grace-ms)))
      (finally (.destroyForcibly process)))))

(deftest ^{:stratum 1} test-an-interrupt-is-kept-and-never-cuts-the-waits
  (let [process (started! ["sh" "-c" stubborn-tree])
        tree (tree-of process)]
    (try
      (.interrupt (Thread/currentThread))
      (let [stopped? (subprocess/stop-tree! process grace-ms)
            still-interrupted? (Thread/interrupted)]
        (testing "given an interrupted caller → the tree is still stopped, and the interrupt survives the call"
          (is (true? stopped?))
          (is (empty? (alive tree)))
          (is (true? still-interrupted?))))
      (finally (kill! tree)))))
