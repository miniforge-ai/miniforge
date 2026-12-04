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
(ns ai.miniforge.llm.agent-process-exit-test
  "A registry's stop takes every registered process tree down, and a closed
   registry starts nothing. The stop is called directly; the test JVM does
   not exit."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.llm.protocols.impl.llm-client.process-registry :as sut]
   [ai.miniforge.subprocess.interface :as process-tree]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io BufferedReader InputStreamReader]
   [java.lang ProcessHandle]
   [java.util.concurrent RejectedExecutionException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private stop-grace-ms
  "Grace for each stop phase. The stubs exit on their first SIGTERM, so a
   passing run never spends it."
  1000)

(def ^{:stratum 0} ^:private stub-cli-cmd
  "A stub agent CLI that runs until its stdin closes, then exits 0."
  ["cat"])

(def ^{:stratum 0} ^:private stub-tree-cmd
  "A stub agent CLI with one child: it prints the child's pid, then waits.
   On SIGTERM it reaps the child before exiting, as an agent CLI stopping
   its MCP servers does, so no zombie is left for a container PID 1 that
   does not reap."
  ["sh" "-c" "trap 'wait; exit' TERM; sleep 600 & echo $!; wait"])

(def ^{:stratum 0} ^:private exiting-cmd
  "A process that exits at once."
  ["true"])

(defn- ^{:stratum 0} builder
  ^ProcessBuilder [cmd]
  (ProcessBuilder. ^java.util.List cmd))

(defn- ^{:stratum 0} first-line
  [^Process process]
  (.readLine (BufferedReader. (InputStreamReader. (.getInputStream process)))))

(defn- ^{:stratum 0} kill!
  "Test cleanup, so a failing run does not leave 10-minute sleeps behind."
  [handles]
  (run! #(.destroyForcibly ^ProcessHandle %) handles))

(defn- ^{:stratum 0} rejecting-future-call
  "`future-call` once `shutdown-agents` has run."
  [_]
  (throw (RejectedExecutionException.)))

(defn- ^{:stratum 0} thrown-category
  "The :anomaly/category `f` throws, or nil when it returns."
  [f]
  (try+
    (f)
    nil
    (catch map? anomaly
      (:anomaly/category anomaly))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} child-handle
  "The stub tree's child, from the pid its parent printed."
  ^ProcessHandle [process]
  (.get (ProcessHandle/of (parse-long (first-line process)))))

(defn- ^{:stratum 1} exited-process
  []
  (doto (.start (builder exiting-cmd))
    (.waitFor)))

(deftest ^{:stratum 1} test-a-closed-registry-starts-nothing
  (testing "given a registry whose exit stop has begun → start! throws :anomalies/interrupted and registers nothing"
    (let [reg (sut/registry)]
      (sut/stop-registered! reg stop-grace-ms)
      (is (= :anomalies/interrupted
             (thrown-category #(sut/start! reg (builder stub-cli-cmd)))))
      (is (= #{} (sut/processes reg))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-exit-stop-takes-down-each-registered-tree
  (testing "given a registered stub agent with a child, and the agent pool shut down as the CLI may do before exiting → the exit hook's stop leaves neither alive"
    (let [reg (sut/registry)
          process (sut/start! reg (builder stub-tree-cmd))
          child (child-handle process)]
      (try
        (is (.isAlive process))
        (is (.isAlive child))
        (with-redefs [future-call rejecting-future-call]
          (sut/stop-registered! reg stop-grace-ms))
        (is (not (.isAlive process)) "the agent was stopped")
        (is (not (.isAlive child)) "its child was stopped")
        (finally
          (kill! [(.toHandle process) child]))))))

(deftest ^{:stratum 2} test-an-exited-process-is-skipped
  (testing "given a process that already exited → the stop does not signal it and does not throw"
    (let [process (exited-process)
          stopped (atom [])]
      (with-redefs [process-tree/stop-tree! (fn [p _] (swap! stopped conj p))]
        (sut/stop-trees! [process] stop-grace-ms))
      (is (= [] @stopped)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.llm.agent-process-exit-test)
  :leave-this-here)
