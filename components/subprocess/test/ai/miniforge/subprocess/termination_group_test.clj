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
  "stop-group!'s quick cases on real children the test starts: a leader
   pid that is no group's, a child left in this process's group, and a
   leader still running. The cases that wait out the ownership margin or a
   grace period are in the miniforge project's
   termination-group-integration-test. No pid in these tests is written by
   hand; each comes from a child, except 0, which stop-group! must refuse
   before it looks anything up."
  (:require
   [ai.miniforge.subprocess.group-fixtures :as fixtures]
   [ai.miniforge.subprocess.interface :as sut]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-leader-without-a-group-pid-is-refused-test
  (testing "no leader, or a leader pid that is no group's: refused before the pid is looked up, nothing signalled"
    (is (= {:stopped? false :refused :no-leader} (sut/stop-group! nil fixtures/grace-ms)))
    (is (= {:stopped? false :refused :not-a-group}
           (sut/stop-group! {:pid 0 :start (Instant/now)} fixtures/grace-ms)))))

(deftest ^{:stratum 0} a-child-in-this-group-is-left-alone-test
  (testing "a process started without a session of its own exits, leaving a child in this process's group: no member, the child runs on"
    (let [process (fixtures/start! ["sh" "-c" "sleep 30 >/dev/null 2>&1 & echo $!; read x; exit 0"])
          leader (sut/group-leader process)
          children (fixtures/handles (fixtures/printed-pids process 1))]
      (try
        (is (zero? (fixtures/exit! process)))
        (is (= {:stopped? true :members 0} (sut/stop-group! leader fixtures/grace-ms)))
        (is (every? #(.isAlive ^ProcessHandle %) children))
        (finally (fixtures/clean-up! children))))))

(deftest ^{:stratum 0} a-live-leader-is-refused-test
  (testing "the leader has not exited: refused, nothing signalled"
    (when-let [launcher (fixtures/session-launcher)]
      (let [leader-process (fixtures/start! (into launcher ["sh" "-c" "read x; exit 0"]))
            leader (sut/group-leader leader-process)]
        (is (= {:stopped? false :refused :leader-alive} (sut/stop-group! leader fixtures/grace-ms)))
        (is (.isAlive leader-process))
        (is (zero? (fixtures/exit! leader-process)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.subprocess.termination-group-test)
  :leave-this-here)
