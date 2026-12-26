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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline-test
  "The argv each adapter starts in the environment. The supervisor's
   behavior under real processes is pinned in the miniforge project's
   environment-deadline-integration-test."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-exec :as kubernetes-exec]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as sut]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} deadline-ms
  "A deadline that is not a whole number of seconds, so rounding shows."
  1500)

(def ^{:stratum 0 :private true} deadline-args
  "The supervisor's arguments for `deadline-ms`: exact seconds, then whole
   seconds rounded up for a `sleep` that takes no fractions."
  ["1.500" "2"])

(deftest ^{:stratum 0} command-argv-test
  (testing "a string runs under sh -c; an argv runs as it is"
    (is (= ["sh" "-c" "make test"] (sut/command-argv "make test")))
    (is (= ["make" "test"] (sut/command-argv ["make" "test"])))))

(deftest ^{:stratum 0} deadline-seconds-ignores-the-default-locale-test
  (testing "a default locale with other digits still gives sleep ASCII digits"
    (let [before (Locale/getDefault)]
      (try
        (Locale/setDefault (Locale/forLanguageTag "ar-EG"))
        (is (= "0.300" (sut/deadline-seconds 300)))
        (finally (Locale/setDefault before))))))

(deftest ^{:stratum 0} mark-timed-out-test
  (let [past    (System/nanoTime)
        ahead   (deadline/after-ms 60000)
        marked? (fn [exit close-at]
                  (:timed-out? (sut/mark-timed-out {:ok? true :data {:exit-code exit}} close-at)))]
    (testing "given the timeout code and a deadline that has passed → timed out"
      (is (true? (marked? process/timeout-exit-code past))))
    (testing "given the timeout code before the deadline, or with none → the command's own exit"
      (is (nil? (marked? process/timeout-exit-code ahead)))
      (is (nil? (marked? process/timeout-exit-code nil))))
    (testing "given another code from a command that ended as its deadline passed → its own exit"
      (is (nil? (marked? 0 past)))
      (is (nil? (marked? 1 past))))))

;; The script is checked as text: a run that reached an unguarded `kill`
;; with pid 1 would signal every process the user owns.
(deftest ^{:stratum 0} the-supervisor-signals-no-pid-it-did-not-start-test
  (testing "given the script → a check refusing empty, non-numeric, 0 and 1 pids comes before every kill"
    (let [guard (str/index-of sut/supervisor-script "''|*[!0-9]*|0|1) exit")
          first-kill (str/index-of sut/supervisor-script "kill ")]
      (is (some? guard))
      (is (< guard first-kill)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} supervised-argv-test
  (testing "no deadline: the argv runs as it is"
    (is (= ["true"] (sut/supervised-argv nil ["true"])))
    (is (= ["true"] (sut/supervised-argv 0 ["true"]))))
  (testing "a deadline: the supervisor gets it to the millisecond, and as whole seconds"
    (is (= (concat ["sh" "-c" sut/supervisor-script "sh"] deadline-args ["echo" "a b"])
           (sut/supervised-argv deadline-ms ["echo" "a b"])))
    (is (= ["0.001" "1"] (subvec (sut/supervised-argv 1 ["true"]) 4 6)))
    (is (= ["0.100" "1"] (subvec (sut/supervised-argv 99.5 ["true"]) 4 6))
        "a fraction of a millisecond rounds up"))
  (testing "the host waits past the deadline, or not at all without one"
    (is (= (+ deadline-ms sut/host-grace-ms) (sut/host-timeout-ms deadline-ms)))
    (is (nil? (sut/host-timeout-ms nil)))))

(deftest ^{:stratum 1} exec-argv-test
  (testing "no deadline: kubectl runs the command as it is"
    (is (= ["k" "exec" "p" "-n" "ns" "-c" "task" "--" "sh" "-c" "ls"]
           (kubernetes-exec/exec-argv "k" "ns" "p" nil nil "ls"))))
  (testing "a deadline: kubectl passes its stdin to the supervisor, which runs the command"
    (is (= (concat ["k" "exec" "p" "-n" "ns" "-c" "task" "-i" "--" "sh" "-c" sut/supervisor-script "sh"]
                   deadline-args ["true"])
           (kubernetes-exec/exec-argv "k" "ns" "p" deadline-ms nil ["true"]))))
  (testing "a workdir: the command runs in it, under the supervisor when there is a deadline"
    (is (= ["k" "exec" "p" "-n" "ns" "-c" "task" "--" "sh" "-c" kubernetes-exec/run-in-workdir "sh" "/w" "sh" "-c" "ls"]
           (kubernetes-exec/exec-argv "k" "ns" "p" nil "/w" "ls")))
    (is (= (concat ["k" "exec" "p" "-n" "ns" "-c" "task" "-i" "--" "sh" "-c" sut/supervisor-script "sh"]
                   deadline-args ["sh" "-c" kubernetes-exec/run-in-workdir "sh" "/w" "true"])
           (kubernetes-exec/exec-argv "k" "ns" "p" deadline-ms "/w" ["true"])))))

(comment
  (sut/supervised-argv deadline-ms ["true"]))
