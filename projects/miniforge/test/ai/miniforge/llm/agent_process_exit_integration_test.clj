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
(ns ai.miniforge.llm.agent-process-exit-integration-test
  "The exit hook's group stops on real stub agents that outlive the
   ownership margin or hold a stop back: the exit stop's wait outlasts a
   group stop in progress, waits for one not yet begun, and an agent in a
   session of its own leaves nothing in its group when it exits. Each case
   takes 0.5 s or more, so these run here rather than in the llm
   component's agent-process-exit-test."
  (:require
   [ai.miniforge.llm.agent-process-fixtures :as fixtures]
   [ai.miniforge.llm.protocols.impl.llm-client.agent-processes :as agent-processes]
   [ai.miniforge.llm.protocols.impl.llm-client.group-stops :as group-stops]
   [ai.miniforge.subprocess.interface :as process-tree]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.lang ProcessHandle]
   [java.time Duration Instant]
   [java.util.concurrent TimeUnit TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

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

(defn- ^{:stratum 0} gone?
  "True once `handle` has exited, false when `fixtures/exit-wait-ms` passes first."
  [^ProcessHandle handle]
  (try
    (.get (.onExit handle) fixtures/exit-wait-ms TimeUnit/MILLISECONDS)
    true
    (catch TimeoutException _ false)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-exit-stop-waits-for-a-group-stop-in-progress
  (testing "given an agent that exited, leaving a child that ignores SIGTERM, and its group stop still running → the exit stop's wait returns only once both are gone"
    (when (#'agent-processes/session-launcher)
      (let [process (agent-processes/start! (fixtures/builder stubborn-leaving-cmd))
            left (vec (fixtures/live-handles (map parse-long (take 2 (fixtures/output-lines process)))))]
        (try
          (is (= 2 (count left)))
          (outlive-margin! left)
          (.close (.getOutputStream process))
          (is (.waitFor process fixtures/exit-wait-ms TimeUnit/MILLISECONDS))
          (group-stops/await! (#'agent-processes/exit-stop-grace-ms))
          (is (not-any? #(.isAlive ^ProcessHandle %) left) "the wait outlasted the stop")
          (finally
            (fixtures/kill! (filter #(.isAlive ^ProcessHandle %) left))))))))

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
            (is (not= :blocked (deref runner fixtures/exit-wait-ms :blocked)))
            (is (realized? stop))
            (is (not (contains? @group-stops/pending stop)))
            (finally
              (deliver held true)
              (group-stops/finish! stop))))))))

(deftest ^{:stratum 1} test-an-exited-agent-leaves-nothing-in-its-group
  (testing "given an agent CLI in a session of its own that exits 0, leaving a child and a detached grandchild holding its stdout → both are stopped, and its stdout reaches EOF"
    (when (#'agent-processes/session-launcher)
      (let [process (agent-processes/start! (fixtures/builder leaving-cmd))
            lines (fixtures/output-lines process)
            left (vec (fixtures/live-handles (map parse-long (take 2 lines))))
            eof (future (doall (drop 2 lines)))]
        (try
          (is (= 2 (count left)))
          (outlive-margin! left)
          (.close (.getOutputStream process))
          (is (.waitFor process fixtures/exit-wait-ms TimeUnit/MILLISECONDS))
          (is (every? gone? left) "the child and grandchild were stopped")
          (is (= [] (deref eof fixtures/exit-wait-ms :blocked)) "stdout closed with them")
          (finally
            (fixtures/kill! (filter #(.isAlive ^ProcessHandle %) left))))))))

(deftest ^{:stratum 1} test-the-exit-stop-waits-for-a-group-stop-not-yet-begun
  (testing "given an agent that exited and left the registry, its exit callback held back → the exit stop's wait holds until the group stop has run"
    (when (#'agent-processes/session-launcher)
      (let [held (promise)
            on-exit @#'agent-processes/stop-group-on-exit!
            bound-ms (wait-bound-ms (#'agent-processes/exit-stop-grace-ms))]
        (with-redefs-fn {#'agent-processes/stop-group-on-exit! (fn [process stop] (future @held (on-exit process stop)))
                         #'process-tree/stop-group! (constantly refused-stop)}
          #(let [process (agent-processes/start! (fixtures/builder fixtures/stub-cli-cmd))]
             (try
               (.close (.getOutputStream process))
               (is (.waitFor process fixtures/exit-wait-ms TimeUnit/MILLISECONDS))
               (is (fixtures/deregistered? agent-processes/registry process))
               (let [wait (future (group-stops/await! (#'agent-processes/exit-stop-grace-ms)) :returned)]
                 (is (= :waiting (deref wait held-ms :waiting)) "the wait holds while the group stop has not begun")
                 (deliver held true)
                 (is (= :returned (deref wait (- bound-ms held-ms held-ms) :waiting)) "and ends once it has run, before its bound"))
               (finally
                 (deliver held true)
                 (.destroyForcibly process)))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.llm.agent-process-exit-integration-test)
  :leave-this-here)
