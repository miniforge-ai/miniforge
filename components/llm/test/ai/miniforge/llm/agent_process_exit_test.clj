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
   called directly; the test JVM does not exit. An agent in a session of
   its own leaves nothing in its group when it exits."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.llm.protocols.impl.llm-client.agent-processes :as agent-processes]
   [ai.miniforge.llm.protocols.impl.llm-client.group-stops :as group-stops]
   [ai.miniforge.llm.protocols.impl.llm-client.process-registry :as sut]
   [ai.miniforge.llm.protocols.impl.llm-client.stream-exec :as stream-exec]
   [ai.miniforge.llm.protocols.impl.llm-client.subprocess :as subprocess]
   [ai.miniforge.subprocess.interface :as process-tree]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io BufferedReader InputStreamReader]
   [java.lang ProcessHandle]
   [java.time Duration Instant]
   [java.util.concurrent RejectedExecutionException TimeUnit TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private exit-wait-ms
  "Bound on waiting for a stub to exit or to leave the registry. A deadline,
   not a sleep: the full wait is only spent when the behaviour is broken."
  5000)

(def ^{:stratum 0} ^:private stop-grace-ms
  "Grace for each stop phase. The stubs exit on their first SIGTERM, so a
   passing run never spends it."
  1000)

(def ^{:stratum 0} ^:private held-ms
  "How long a test holds a group stop back before checking that the exit
   stop's wait is still waiting: well below that wait's bound."
  500)

(def ^{:stratum 0} ^:private short-grace-ms
  "A grace short enough that waiting out the exit stop's whole bound,
   two of these and `group-stops/slack-ms`, stays quick."
  100)

(def ^{:stratum 0} ^:private refused-stop
  "What `stop-group!` returns when it refuses, signalling nothing."
  {:stopped? false :refused :no-leader})

(def ^{:stratum 0} ^:private stub-cli-cmd
  "A stub agent CLI that runs until its stdin closes, then exits 0."
  ["cat"])

(def ^{:stratum 0} ^:private long-running-cmd
  "A stub agent CLI that outlives the test unless stopped."
  ["sleep" "600"])

(def ^{:stratum 0} ^:private stub-tree-cmd
  "A stub agent CLI with one child: it prints the child's pid, then waits.
   On SIGTERM it reaps the child before exiting, as an agent CLI stopping
   its MCP servers does, so no zombie is left for a container PID 1 that
   does not reap."
  ["sh" "-c" "trap 'wait; exit' TERM; sleep 600 & echo $!; wait"])

(def ^{:stratum 0} ^:private leaving-cmd
  "A stub agent CLI that starts a child and, through a subshell that
   exits, a detached grandchild, prints both pids, and exits 0 once its
   stdin closes. The grandchild keeps the stub's stdout open."
  ["sh" "-c" "sleep 30 >/dev/null 2>&1 & echo $!; (sleep 30 & echo $!); read x; exit 0"])

(def ^{:stratum 0} ^:private stubborn-leaving-cmd
  "As `leaving-cmd`, but the child ignores SIGTERM, so stopping the group
   takes the grace period and a SIGKILL."
  ["sh" "-c" (str "(trap '' TERM; exec sleep 30) >/dev/null 2>&1 & echo $!; "
                  "(sleep 30 >/dev/null 2>&1 & echo $!); read x; exit 0")])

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

(defn- ^{:stratum 0} builder
  ^ProcessBuilder [cmd]
  (ProcessBuilder. ^java.util.List cmd))

(defn- ^{:stratum 0} output-lines
  [^Process process]
  (line-seq (BufferedReader. (InputStreamReader. (.getInputStream process)))))

(defn- ^{:stratum 0} kill!
  "Test cleanup, so a failing run does not leave 10-minute sleeps behind."
  [handles]
  (run! #(.destroyForcibly ^ProcessHandle %) handles))

(defn- ^{:stratum 0} live-handles
  [pids]
  (keep #(.orElse (ProcessHandle/of %) nil) pids))

(defn- ^{:stratum 0} deliver-once-gone!
  [left reg process]
  (when-not (contains? (sut/processes reg) process)
    (deliver left true)))

(defn- ^{:stratum 0} outlive-margin!
  "Wait until each of `handles` started more than the ownership margin
   ago, by the start time `stop-group!` reads, as the members an agent
   leaves after running a while did. A handle with no start time is not
   waited for."
  [handles]
  (doseq [^ProcessHandle h handles]
    (when-let [^Instant start (.orElse (.startInstant (.info h)) nil)]
      (let [left (.toMillis (Duration/between (Instant/now) (.plusMillis start (inc process-tree/ownership-margin-ms))))]
        (when (pos? left) (Thread/sleep left))))))

(defn- ^{:stratum 0} elapsed-ms
  [start-ns]
  (quot (- (System/nanoTime) start-ns) group-stops/nanos-per-ms))

(defn- ^{:stratum 0} wait-bound-ms
  "The exit stop's wait for group stops with `grace-ms`, at most."
  [grace-ms]
  (+ (* 2 grace-ms) group-stops/slack-ms))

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

(defn- ^{:stratum 1} gone?
  "True once `handle` has exited, false when `exit-wait-ms` passes first."
  [^ProcessHandle handle]
  (try
    (.get (.onExit handle) exit-wait-ms TimeUnit/MILLISECONDS)
    true
    (catch TimeoutException _ false)))

(def ^{:stratum 1} ^:private signal-reporting-cmd
  "A stub agent CLI that prints its parent's, its own and its child's pids,
   then reports the first of SIGINT and SIGTERM to reach it, and exits. A
   shell runs pending traps in signal-number order, so a SIGINT sent before
   a SIGTERM is the one reported."
  ["sh" "-c" "trap 'echo interrupted; exit' INT; trap 'echo \"$1\"; exit' TERM; sleep 600 & echo $PPID $$ $!; wait"
   "sh" missed-ctrl-c-report])

(defn- ^{:stratum 1} deregistered?
  "True once `process` leaves `reg`, false when `exit-wait-ms` passes first."
  [reg process]
  (let [left (promise)
        check! #(deliver-once-gone! left reg process)]
    (add-watch reg left (fn [_ _ _ _] (check!)))
    (check!)
    (try
      (deref left exit-wait-ms false)
      (finally
        (remove-watch reg left)))))

(defn- ^{:stratum 1} child-handle
  "The stub tree's child, from the pid its parent printed."
  ^ProcessHandle [process]
  (.get (ProcessHandle/of (parse-long (first (output-lines process))))))

(defn- ^{:stratum 1} ctrl-c-group!
  "True when the group existed."
  [pgid]
  (zero? (.waitFor (.start (builder (conj ctrl-c-cmd (str pgid)))))))

(defn- ^{:stratum 1} launched-cmd
  "The command `agent-processes/start!` runs for `cmd`."
  [cmd]
  (with-redefs-fn {#'sut/start! (fn [_ ^ProcessBuilder b] (vec (.command b)))
                   #'agent-processes/stop-group-on-exit! (fn [_ stop] (group-stops/finish! stop))}
    #(agent-processes/start! (builder cmd))))

(defn- ^{:stratum 1} exited-process
  []
  (doto (.start (builder exiting-cmd))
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
             (thrown-category #(sut/start! reg (builder stub-cli-cmd)))))
      (is (= #{} (sut/processes reg))))))

(deftest ^{:stratum 1} test-the-exit-stop-waits-for-a-group-stop-in-progress
  (testing "given an agent that exited, leaving a child that ignores SIGTERM, and its group stop still running → the exit stop's wait returns only once both are gone"
    (when (#'agent-processes/session-launcher)
      (let [process (agent-processes/start! (builder stubborn-leaving-cmd))
            left (vec (live-handles (map parse-long (take 2 (output-lines process)))))]
        (try
          (is (= 2 (count left)))
          (outlive-margin! left)
          (.close (.getOutputStream process))
          (is (.waitFor process exit-wait-ms TimeUnit/MILLISECONDS))
          (group-stops/await! (#'agent-processes/exit-stop-grace-ms))
          (is (not-any? #(.isAlive ^ProcessHandle %) left) "the wait outlasted the stop")
          (finally
            (kill! (filter #(.isAlive ^ProcessHandle %) left))))))))

(deftest ^{:stratum 1} test-the-exit-stop-waits-for-a-group-stop-whose-thread-has-not-started
  (testing "given an enrolled group stop whose thread is held from starting → the exit stop's wait runs to its bound; once the stop runs, it is finished and leaves the pending set"
    (let [stop (group-stops/enroll!)
          held (promise)
          started (System/nanoTime)]
      (with-redefs [process-tree/stop-group! (constantly refused-stop)]
        (let [runner (future @held (.join (group-stops/start! stop nil short-grace-ms)))]
          (try
            (group-stops/await! short-grace-ms)
            (is (<= (dec (wait-bound-ms short-grace-ms)) (elapsed-ms started)) "the wait ran to its bound")
            (is (not (realized? stop)))
            (deliver held true)
            (is (not= :blocked (deref runner exit-wait-ms :blocked)))
            (is (realized? stop))
            (is (not (contains? @group-stops/pending stop)))
            (finally
              (deliver held true)
              (group-stops/finish! stop))))))))

(deftest ^{:stratum 1} test-a-failed-launch-leaves-no-stop-pending
  (testing "given a launch the registry refuses, its exit stop having begun → start! throws :anomalies/interrupted and leaves no group stop for the exit stop to wait for"
    (when (#'agent-processes/session-launcher)
      (let [closed (sut/registry)
            start sut/start!
            before (set @group-stops/pending)]
        (sut/stop-registered! closed stop-grace-ms)
        (with-redefs [sut/start! (fn [_ b] (start closed b))]
          (is (= :anomalies/interrupted
                 (thrown-category #(agent-processes/start! (builder stub-cli-cmd))))))
        (is (empty? (remove before @group-stops/pending)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-agent-process-is-registered-until-it-exits
  (testing "given a stub agent CLI → registered while it runs, deregistered after a normal exit"
    (let [process (agent-processes/start! (builder stub-cli-cmd))]
      (try
        (is (contains? (sut/processes agent-processes/registry) process))
        (is (realized? @#'agent-processes/exit-hook) "the start installed the exit hook")
        (is (pos-int? (#'agent-processes/exit-stop-grace-ms)) "the exit stop's grace is configured")
        (.close (.getOutputStream process))
        (is (.waitFor process exit-wait-ms TimeUnit/MILLISECONDS))
        (is (zero? (.exitValue process)) "the stub exited on its own")
        (is (deregistered? agent-processes/registry process))
        (finally
          (.destroyForcibly process))))))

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

(deftest ^{:stratum 2} test-a-ctrl-c-to-miniforges-group-misses-its-agents
  (testing "given an agent CLI started by a terminal's foreground job, and a Ctrl-C to that job's whole group → the Ctrl-C misses the agent, leaving it for the exit stop"
    (let [job (.start (builder (into foreground-group-cmd (launched-cmd signal-reporting-cmd))))
          lines (output-lines job)
          [pgid agent child] (map parse-long (str/split (first lines) #" "))]
      (try
        (is (ctrl-c-group! pgid))
        (run! #(.destroy ^ProcessHandle %) (live-handles [agent]))
        (is (= missed-ctrl-c-report (second lines)) "the Ctrl-C did not reach the agent")
        (finally
          (kill! (live-handles [agent child pgid]))
          (.destroyForcibly job))))))

(deftest ^{:stratum 2} test-an-exited-agent-leaves-nothing-in-its-group
  (testing "given an agent CLI in a session of its own that exits 0, leaving a child and a detached grandchild holding its stdout → both are stopped, and its stdout reaches EOF"
    (when (#'agent-processes/session-launcher)
      (let [process (agent-processes/start! (builder leaving-cmd))
            lines (output-lines process)
            left (vec (live-handles (map parse-long (take 2 lines))))
            eof (future (doall (drop 2 lines)))]
        (try
          (is (= 2 (count left)))
          (outlive-margin! left)
          (.close (.getOutputStream process))
          (is (.waitFor process exit-wait-ms TimeUnit/MILLISECONDS))
          (is (every? gone? left) "the child and grandchild were stopped")
          (is (= [] (deref eof exit-wait-ms :blocked)) "stdout closed with them")
          (finally
            (kill! (filter #(.isAlive ^ProcessHandle %) left))))))))

(deftest ^{:stratum 2} test-the-exit-stop-waits-for-a-group-stop-not-yet-begun
  (testing "given an agent that exited and left the registry, its exit callback held back → the exit stop's wait holds until the group stop has run"
    (when (#'agent-processes/session-launcher)
      (let [held (promise)
            on-exit @#'agent-processes/stop-group-on-exit!
            bound-ms (wait-bound-ms (#'agent-processes/exit-stop-grace-ms))]
        (with-redefs-fn {#'agent-processes/stop-group-on-exit! (fn [process stop] (future @held (on-exit process stop)))
                         #'process-tree/stop-group! (constantly refused-stop)}
          #(let [process (agent-processes/start! (builder stub-cli-cmd))]
             (try
               (.close (.getOutputStream process))
               (is (.waitFor process exit-wait-ms TimeUnit/MILLISECONDS))
               (is (deregistered? agent-processes/registry process))
               (let [wait (future (group-stops/await! (#'agent-processes/exit-stop-grace-ms)) :returned)]
                 (is (= :waiting (deref wait held-ms :waiting)) "the wait holds while the group stop has not begun")
                 (deliver held true)
                 (is (= :returned (deref wait (- bound-ms held-ms held-ms) :waiting)) "and ends once it has run, before its bound"))
               (finally
                 (deliver held true)
                 (.destroyForcibly process)))))))))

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
