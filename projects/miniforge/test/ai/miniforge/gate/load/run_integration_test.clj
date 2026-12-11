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
(ns ai.miniforge.gate.load.run-integration-test
  "A gate command runs on the host with its exit status and both streams
   kept, and is stopped past its bound. Each test starts real processes."
  (:require [ai.miniforge.gate.load.run :as sut]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private both-streams-command
  "Writes one line to each stream and exits with `both-streams-exit`."
  ["sh" "-c" "echo to-out; echo to-err >&2; exit 3"])

(def ^{:stratum 0} ^:private both-streams-exit 3)

(def ^{:stratum 0} ^:private outliving-command
  "Outlives `short-bound-ms` by far."
  ["sleep" "60"])

(def ^{:stratum 0} ^:private short-bound-ms
  "Small enough that the stop path, not the command, ends the run."
  300)

(def ^{:stratum 0} ^:private stop-budget-ms
  "Upper bound on a stopped run: the bound plus SIGTERM's grace and output
   settling, far under the command's 60 s."
  15000)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} host-run-keeps-exit-and-both-streams-test
  (testing "given a command that writes both streams → its exit and each stream's text"
    (let [outcome (sut/run-on-host {} both-streams-command short-bound-ms)]
      (is (= both-streams-exit (:exit outcome)))
      (is (= "to-out" (str/trim (:out outcome))))
      (is (= "to-err" (str/trim (:err outcome))))
      (is (false? (:timed-out? outcome))))))

(deftest ^{:stratum 1} host-run-past-its-bound-is-stopped-test
  (testing "given a command that outlives the bound → stopped, timed out, no exit status"
    (let [started (System/currentTimeMillis)
          outcome (sut/run-on-host {} outliving-command short-bound-ms)
          elapsed (- (System/currentTimeMillis) started)]
      (is (:timed-out? outcome))
      (is (nil? (:exit outcome)))
      (is (< elapsed stop-budget-ms)))))
