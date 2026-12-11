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
(ns ai.miniforge.subprocess.termination-group-integration-test
  "stop-group! on real children that outlive the ownership margin: a
   leader in a session of its own starts children, then exits. Each case
   waits out the margin, and a child that ignores SIGTERM waits out the
   grace period, so these run here rather than in the subprocess
   component's tests. No pid is written by hand; each comes from a child."
  (:require
   [ai.miniforge.subprocess.group-fixtures :as fixtures]
   [ai.miniforge.subprocess.interface :as sut]
   [ai.miniforge.subprocess.termination :as termination]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.time Duration Instant)
   (java.util.concurrent TimeUnit TimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} exit-wait-ms
  "Bound on waiting for a process to exit: a deadline, not a sleep."
  10000)

(def ^{:stratum 0} leaving-script
  "Starts a child that ignores SIGTERM and, through a subshell that
   exits, a detached grandchild, prints both pids, and exits 0 once its
   stdin closes. Both stay in its group."
  (str "(trap '' TERM; exec sleep 30) >/dev/null 2>&1 & echo $!; "
       "(sleep 30 >/dev/null 2>&1 & echo $!); read x; exit 0"))

(def ^{:stratum 0} leaving-and-staying-script
  "Run with a session launcher as its arguments: starts a child through
   the launcher, so it leads a session and group of its own, and a child
   that stays in this group, prints both pids, and exits 0 once its stdin
   closes."
  (str "\"$@\" sleep 30 >/dev/null 2>&1 & echo $!; "
       "sleep 30 >/dev/null 2>&1 & echo $!; read x; exit 0"))

(defn- ^{:stratum 0} outlive-margin!
  "Wait until each of `handles` started more than the ownership margin
   ago, by the start time `stop-group!` reads, as the members an agent
   leaves after running a while did. A handle with no start time is not
   waited for."
  [handles]
  (doseq [^ProcessHandle h handles]
    (when-let [^Instant start (.orElse (.startInstant (.info h)) nil)]
      (let [left (.toMillis (Duration/between (Instant/now) (.plusMillis start (inc sut/ownership-margin-ms))))]
        (when (pos? left) (Thread/sleep left))))))

(defn- ^{:stratum 0} second-listing
  "A `termination/process-groups` whose first call lists the groups with
   `listing-fn`, the real one, and whose later calls give `f` of that
   listing."
  [listing-fn f]
  (let [calls (atom 0)]
    (fn [dir timeout-ms]
      (let [groups (listing-fn dir timeout-ms)]
        (if (= 1 (swap! calls inc)) groups (f groups))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exited?
  "True once `handle` has exited, false when `exit-wait-ms` passes first."
  [^ProcessHandle handle]
  (try
    (.get (.onExit handle) exit-wait-ms TimeUnit/MILLISECONDS)
    true
    (catch TimeoutException _ false)))

(deftest ^{:stratum 1} a-second-listing-without-this-process-is-refused-test
  (testing "the second listing is empty, or lacks this process: refused as :unlisted, the members run on"
    (when-let [launcher (fixtures/session-launcher)]
      (let [leader-process (fixtures/start! (into launcher ["sh" "-c" leaving-script]))
            leader (sut/group-leader leader-process)
            left (fixtures/handles (fixtures/printed-pids leader-process 2))
            own (.pid (ProcessHandle/current))
            real termination/process-groups]
        (try
          (is (zero? (fixtures/exit! leader-process)))
          (doseq [f [(constantly {}) #(dissoc % own)]]
            (with-redefs [termination/process-groups (second-listing real f)]
              (is (= {:stopped? false :refused :unlisted} (sut/stop-group! leader fixtures/grace-ms))))
            (is (every? #(.isAlive ^ProcessHandle %) left)))
          (finally (fixtures/clean-up! left)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-exited-leaders-group-is-stopped-test
  (testing "a leader in its own session exits 0, leaving a child that ignores SIGTERM and a detached grandchild: both are stopped"
    (when-let [launcher (fixtures/session-launcher)]
      (let [leader-process (fixtures/start! (into launcher ["sh" "-c" leaving-script]))
            leader (sut/group-leader leader-process)
            left (fixtures/handles (fixtures/printed-pids leader-process 2))]
        (try
          (is (= 2 (count left)))
          (is (= (when (termination/process-sessions nil termination/listing-timeout-ms) (:pid leader))
                 (:session leader))
              "where ps gives session ids, the leader's is its own pid")
          (outlive-margin! left)
          (is (zero? (fixtures/exit! leader-process)))
          (is (every? #(.isAlive ^ProcessHandle %) left))
          (is (= {:stopped? true :members 2} (sut/stop-group! (assoc leader :exited (Instant/now)) fixtures/grace-ms)))
          (is (every? exited? left))
          (finally (fixtures/clean-up! left)))))))

(deftest ^{:stratum 2} a-child-that-left-the-group-is-spared-test
  (testing "a leader in its own session exits, leaving a child in its group and one that started a session of its own: only the first is stopped"
    (when-let [launcher (fixtures/session-launcher)]
      (let [leader-process (fixtures/start! (into launcher (into ["sh" "-c" leaving-and-staying-script "sh"] launcher)))
            leader (sut/group-leader leader-process)
            [left stayed :as children] (fixtures/handles (fixtures/printed-pids leader-process 2))]
        (try
          (is (= 2 (count children)))
          (outlive-margin! children)
          (is (zero? (fixtures/exit! leader-process)))
          (is (= {:stopped? true :members 1} (sut/stop-group! (assoc leader :exited (Instant/now)) fixtures/grace-ms)))
          (is (exited? stayed))
          (is (.isAlive ^ProcessHandle left) "the child that left the group was not signalled")
          (finally (fixtures/clean-up! children)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.subprocess.termination-group-integration-test)
  :leave-this-here)
