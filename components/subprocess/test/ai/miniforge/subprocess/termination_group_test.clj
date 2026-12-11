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
(ns ai.miniforge.subprocess.termination-group-test
  "stop-group! on real children the test starts: a leader in a session of
   its own that starts a child and a detached grandchild, then exits. No
   pid in these tests is written by hand; each comes from a child, except
   0, which stop-group! must refuse before it looks anything up."
  (:require
   [ai.miniforge.subprocess.interface :as sut]
   [ai.miniforge.subprocess.termination :as termination]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io BufferedReader InputStreamReader)
   (java.lang ProcessHandle)
   (java.time Duration Instant)
   (java.util.concurrent TimeUnit TimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} grace-ms
  "Grace for each stop phase. sleep exits on its first SIGTERM."
  2000)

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

(defn- ^{:stratum 0} on-path?
  [program]
  (some #(.canExecute (io/file % program))
        (str/split (str (System/getenv "PATH")) #":")))

(defn- ^{:stratum 0} start!
  ^Process [argv]
  (.start (ProcessBuilder. ^java.util.List argv)))

(defn- ^{:stratum 0} printed-pids
  "The first `n` lines `process` prints, as pids."
  [^Process process n]
  (mapv parse-long (take n (line-seq (BufferedReader. (InputStreamReader. (.getInputStream process)))))))

(defn- ^{:stratum 0} handles
  [pids]
  (into [] (keep #(.orElse (ProcessHandle/of %) nil)) pids))

(defn- ^{:stratum 0} exit!
  "Close `process`'s stdin and wait for it to exit; its exit code."
  [^Process process]
  (.close (.getOutputStream process))
  (.waitFor process))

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

(defn- ^{:stratum 0} clean-up!
  "Test cleanup: the test's own children that are still running."
  [handles]
  (run! #(.destroyForcibly ^ProcessHandle %) (filter #(.isAlive ^ProcessHandle %) handles)))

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

(defn- ^{:stratum 1} session-launcher
  "A command prefix that runs its argument as the leader of a session of
   its own, keeping its pid, or nil: setsid on Linux, perl's POSIX
   setsid elsewhere, as the llm client's agent processes do."
  []
  (cond
    (on-path? "setsid") ["setsid"]
    (on-path? "perl")   ["perl" "-MPOSIX=setsid" "-e"
                         "setsid; exec {$ARGV[0]} @ARGV or die \"$ARGV[0]: $!\\n\""]))

(defn- ^{:stratum 1} exited?
  "True once `handle` has exited, false when `exit-wait-ms` passes first."
  [^ProcessHandle handle]
  (try
    (.get (.onExit handle) exit-wait-ms TimeUnit/MILLISECONDS)
    true
    (catch TimeoutException _ false)))

(deftest ^{:stratum 1} a-leader-without-a-group-pid-is-refused-test
  (testing "no leader, or a leader pid that is no group's: refused before the pid is looked up, nothing signalled"
    (is (= {:stopped? false :refused :no-leader} (sut/stop-group! nil grace-ms)))
    (is (= {:stopped? false :refused :not-a-group}
           (sut/stop-group! {:pid 0 :start (Instant/now)} grace-ms)))))

(deftest ^{:stratum 1} a-child-in-this-group-is-left-alone-test
  (testing "a process started without a session of its own exits, leaving a child in this process's group: no member, the child runs on"
    (let [process (start! ["sh" "-c" "sleep 30 >/dev/null 2>&1 & echo $!; read x; exit 0"])
          leader (sut/group-leader process)
          children (handles (printed-pids process 1))]
      (try
        (is (zero? (exit! process)))
        (is (= {:stopped? true :members 0} (sut/stop-group! leader grace-ms)))
        (is (every? #(.isAlive ^ProcessHandle %) children))
        (finally (clean-up! children))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-exited-leaders-group-is-stopped-test
  (testing "a leader in its own session exits 0, leaving a child that ignores SIGTERM and a detached grandchild: both are stopped"
    (when-let [launcher (session-launcher)]
      (let [leader-process (start! (into launcher ["sh" "-c" leaving-script]))
            leader (sut/group-leader leader-process)
            left (handles (printed-pids leader-process 2))]
        (try
          (is (= 2 (count left)))
          (is (= (when (termination/process-sessions nil termination/listing-timeout-ms) (:pid leader))
                 (:session leader))
              "where ps gives session ids, the leader's is its own pid")
          (outlive-margin! left)
          (is (zero? (exit! leader-process)))
          (is (every? #(.isAlive ^ProcessHandle %) left))
          (is (= {:stopped? true :members 2} (sut/stop-group! (assoc leader :exited (Instant/now)) grace-ms)))
          (is (every? exited? left))
          (finally (clean-up! left)))))))

(deftest ^{:stratum 2} a-child-that-left-the-group-is-spared-test
  (testing "a leader in its own session exits, leaving a child in its group and one that started a session of its own: only the first is stopped"
    (when-let [launcher (session-launcher)]
      (let [leader-process (start! (into launcher (into ["sh" "-c" leaving-and-staying-script "sh"] launcher)))
            leader (sut/group-leader leader-process)
            [left stayed :as children] (handles (printed-pids leader-process 2))]
        (try
          (is (= 2 (count children)))
          (outlive-margin! children)
          (is (zero? (exit! leader-process)))
          (is (= {:stopped? true :members 1} (sut/stop-group! (assoc leader :exited (Instant/now)) grace-ms)))
          (is (exited? stayed))
          (is (.isAlive ^ProcessHandle left) "the child that left the group was not signalled")
          (finally (clean-up! children)))))))

(deftest ^{:stratum 2} a-second-listing-without-this-process-is-refused-test
  (testing "the second listing is empty, or lacks this process: refused as :unlisted, the members run on"
    (when-let [launcher (session-launcher)]
      (let [leader-process (start! (into launcher ["sh" "-c" leaving-script]))
            leader (sut/group-leader leader-process)
            left (handles (printed-pids leader-process 2))
            own (.pid (ProcessHandle/current))
            real termination/process-groups]
        (try
          (is (zero? (exit! leader-process)))
          (doseq [f [(constantly {}) #(dissoc % own)]]
            (with-redefs [termination/process-groups (second-listing real f)]
              (is (= {:stopped? false :refused :unlisted} (sut/stop-group! leader grace-ms))))
            (is (every? #(.isAlive ^ProcessHandle %) left)))
          (finally (clean-up! left)))))))

(deftest ^{:stratum 2} a-live-leader-is-refused-test
  (testing "the leader has not exited: refused, nothing signalled"
    (when-let [launcher (session-launcher)]
      (let [leader-process (start! (into launcher ["sh" "-c" "read x; exit 0"]))
            leader (sut/group-leader leader-process)]
        (is (= {:stopped? false :refused :leader-alive} (sut/stop-group! leader grace-ms)))
        (is (.isAlive leader-process))
        (is (zero? (exit! leader-process)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.subprocess.termination-group-test)
  :leave-this-here)
