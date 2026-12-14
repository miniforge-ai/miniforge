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
  "An agent CLI process is registered while it runs, and the exit hook's
   stop takes every registered process tree down. The hook's function is
   called directly; the test JVM does not exit. The cases that wait out
   the ownership margin or hold a group stop back are in the miniforge
   project's agent-process-exit-integration-test."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.llm.agent-process-fixtures :as fixtures]
   [ai.miniforge.llm.protocols.impl.llm-client.agent-processes :as agent-processes]
   [ai.miniforge.llm.protocols.impl.llm-client.group-stops :as group-stops]
   [ai.miniforge.llm.protocols.impl.llm-client.process-registry :as sut]
   [ai.miniforge.llm.protocols.impl.llm-client.stream-exec :as stream-exec]
   [ai.miniforge.llm.protocols.impl.llm-client.subprocess :as subprocess]
   [ai.miniforge.subprocess.interface :as process-tree]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.lang ProcessHandle]
   [java.util.concurrent RejectedExecutionException TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private stop-grace-ms
  "Grace for each stop phase. The stubs exit on their first SIGTERM, so a
   passing run never spends it."
  1000)

(def ^{:stratum 0} ^:private long-running-cmd
  "A stub agent CLI that outlives the test unless stopped."
  ["sleep" "600"])

(def ^{:stratum 0} ^:private stub-tree-cmd
  "A stub agent CLI with one child: it prints the child's pid, then waits.
   On SIGTERM it reaps the child before exiting, as an agent CLI stopping
   its MCP servers does, so no zombie is left for a container PID 1 that
   does not reap."
  ["sh" "-c" "trap 'wait; exit' TERM; sleep 600 & echo $!; wait"])

(def ^{:stratum 0} ^:private exiting-cmd
  "A process that exits at once."
  ["true"])

(def ^{:stratum 0} ^:private missed-ctrl-c-report
  "What the signal-reporting stub prints when a SIGTERM reaches it first."
  "terminated")

(def ^{:stratum 0} ^:private foreground-group-cmd
  "Runs the command in its arguments as the child of a shell that leads a
   process group, as an agent CLI is miniforge's when miniforge is a
   terminal's foreground job. The `:` keeps that shell from exec'ing it."
  ["bash" "-c" "set -m; sh -c '\"$@\"; :' sh \"$@\" & wait" "bash"])

(def ^{:stratum 0} ^:private ctrl-c-cmd
  "Sends SIGINT to the process group its argument names, as a terminal's
   Ctrl-C does."
  ["sh" "-c" "kill -s INT -- \"-$1\"" "sh"])

(def ^{:stratum 0} ^:private spawn-paths
  "The client's two ways of starting an agent CLI."
  {:capture #'subprocess/start-capture-process!
   :stream #'stream-exec/start-stream-process!})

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

(defn- ^{:stratum 0} child-handle
  "The stub tree's child, from the pid its parent printed."
  ^ProcessHandle [process]
  (.get (ProcessHandle/of (parse-long (first (fixtures/output-lines process))))))

(defn- ^{:stratum 0} launched-cmd
  "The command `agent-processes/start!` runs for `cmd`."
  [cmd]
  (with-redefs-fn {#'sut/start! (fn [_ ^ProcessBuilder b] (vec (.command b)))
                   #'agent-processes/stop-group-on-exit! (fn [_ stop] (group-stops/finish! stop))}
    #(agent-processes/start! (fixtures/builder cmd))))

(deftest ^{:stratum 0} test-an-agent-process-is-registered-until-it-exits
  (testing "given a stub agent CLI → registered while it runs, deregistered after a normal exit"
    (let [process (agent-processes/start! (fixtures/builder fixtures/stub-cli-cmd))]
      (try
        (is (contains? (sut/processes agent-processes/registry) process))
        (is (realized? @#'agent-processes/exit-hook) "the start installed the exit hook")
        (is (pos-int? (#'agent-processes/exit-stop-grace-ms)) "the exit stop's grace is configured")
        (.close (.getOutputStream process))
        (is (.waitFor process fixtures/exit-wait-ms TimeUnit/MILLISECONDS))
        (is (zero? (.exitValue process)) "the stub exited on its own")
        (is (fixtures/deregistered? agent-processes/registry process))
        (finally
          (.destroyForcibly process))))))

(deftest ^{:stratum 0} test-the-exit-stop-slack-comes-from-the-client-defaults
  (testing "given the shipped llm/client-defaults.edn → the exit waits 1000 ms past its grace periods"
    (is (= 1000 group-stops/slack-ms)))
  (testing "given a slack below 0, or one that is not a whole number → refused by its schema, so loading throws"
    (doseq [bad [-1 1.5 "1s" nil]]
      (is (not (m/validate group-stops/SlackMs bad)) (pr-str bad))))
  (testing "given 0 or more whole milliseconds → accepted"
    (doseq [good [0 1000 60000]]
      (is (m/validate group-stops/SlackMs good) (pr-str good)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private signal-reporting-cmd
  "A stub agent CLI that prints its parent's, its own and its child's pids,
   then reports the first of SIGINT and SIGTERM to reach it, and exits. A
   shell runs pending traps in signal-number order, so a SIGINT sent before
   a SIGTERM is the one reported."
  ["sh" "-c" "trap 'echo interrupted; exit' INT; trap 'echo \"$1\"; exit' TERM; sleep 600 & echo $PPID $$ $!; wait"
   "sh" missed-ctrl-c-report])

(defn- ^{:stratum 1} ctrl-c-group!
  "True when the group existed."
  [pgid]
  (zero? (.waitFor (.start (fixtures/builder (conj ctrl-c-cmd (str pgid)))))))

(defn- ^{:stratum 1} exited-process
  []
  (doto (.start (fixtures/builder exiting-cmd))
    (.waitFor)))

(deftest ^{:stratum 1} test-every-spawn-path-registers-its-agent
  (doseq [[path start] spawn-paths]
    (testing (str "given an agent CLI started on the " (name path) " path → it is registered")
      (let [{:keys [^Process process]} (start long-running-cmd {})]
        (try
          (is (contains? (sut/processes agent-processes/registry) process))
          (finally
            (.destroyForcibly process)))))))

(deftest ^{:stratum 1} test-a-closed-registry-starts-nothing
  (testing "given a registry whose exit stop has begun → start! throws :anomalies/interrupted and registers nothing"
    (let [reg (sut/registry)]
      (sut/stop-registered! reg stop-grace-ms)
      (is (= :anomalies/interrupted
             (thrown-category #(sut/start! reg (fixtures/builder fixtures/stub-cli-cmd)))))
      (is (= #{} (sut/processes reg))))))

(deftest ^{:stratum 1} test-a-failed-launch-leaves-no-stop-pending
  (testing "given a launch the registry refuses, its exit stop having begun → start! throws :anomalies/interrupted and leaves no group stop for the exit stop to wait for"
    (when (#'agent-processes/session-launcher)
      (let [closed (sut/registry)
            start sut/start!
            before (set @group-stops/pending)]
        (sut/stop-registered! closed stop-grace-ms)
        (with-redefs [sut/start! (fn [_ b] (start closed b))]
          (is (= :anomalies/interrupted
                 (thrown-category #(agent-processes/start! (fixtures/builder fixtures/stub-cli-cmd))))))
        (is (empty? (remove before @group-stops/pending)))))))

(deftest ^{:stratum 1} test-the-exit-stop-takes-down-each-registered-tree
  (testing "given a registered stub agent with a child, and the agent pool shut down as the CLI may do before exiting → the exit hook's stop leaves neither alive"
    (let [reg (sut/registry)
          process (sut/start! reg (fixtures/builder stub-tree-cmd))
          child (child-handle process)]
      (try
        (is (.isAlive process))
        (is (.isAlive child))
        (with-redefs [future-call rejecting-future-call]
          (sut/stop-registered! reg stop-grace-ms))
        (is (not (.isAlive process)) "the agent was stopped")
        (is (not (.isAlive child)) "its child was stopped")
        (finally
          (fixtures/kill! [(.toHandle process) child]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-ctrl-c-to-miniforges-group-misses-its-agents
  (testing "given an agent CLI started by a terminal's foreground job, and a Ctrl-C to that job's whole group → the Ctrl-C misses the agent, leaving it for the exit stop"
    (let [job (.start (fixtures/builder (into foreground-group-cmd (launched-cmd signal-reporting-cmd))))
          lines (fixtures/output-lines job)
          [pgid agent child] (map parse-long (str/split (first lines) #" "))]
      (try
        (is (ctrl-c-group! pgid))
        (run! #(.destroy ^ProcessHandle %) (fixtures/live-handles [agent]))
        (is (= missed-ctrl-c-report (second lines)) "the Ctrl-C did not reach the agent")
        (finally
          (fixtures/kill! (fixtures/live-handles [agent child pgid]))
          (.destroyForcibly job))))))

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
