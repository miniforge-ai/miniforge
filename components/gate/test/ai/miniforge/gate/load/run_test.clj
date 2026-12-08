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
(ns ai.miniforge.gate.load.run-test
  "A gate command runs on the host with its exit status and both streams
   kept, is stopped past its bound, and in a governed run goes through the
   executor in the capsule checkout instead."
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

(defn- ^{:stratum 0} recording-executor
  "An :execution/execute-fn that records each [command opts] in CALLS and
   answers with RESULT, shaped as dag-executor's execute! answers."
  [calls result]
  (fn [_executor _env-id command opts]
    (swap! calls conj [command opts])
    result))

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

(deftest ^{:stratum 1} governed-run-goes-through-the-executor-test
  (testing "given an executor → one quoted command in the capsule checkout, bounded"
    (let [calls   (atom [])
          answer  {:ok? false :data {:exit-code 1 :stdout "" :stderr "it's broken"}}
          ctx     {:execution/execute-fn      (recording-executor calls answer)
                   :execution/capsule-workdir "/workspace"}
          outcome (sut/run-in-capsule ctx ["sh" "-c" "echo it's"] short-bound-ms)]
      (is (= [["'sh' '-c' 'echo it'\"'\"'s'" {:timeout-ms short-bound-ms :workdir "/workspace"}]]
             @calls))
      (is (= {:exit 1 :out "" :err "it's broken" :timed-out? false} outcome))))
  (testing "given the executor reports a timeout → timed out"
    (let [ctx {:execution/execute-fn (recording-executor (atom []) {:ok? false :timed-out? true})}]
      (is (:timed-out? (sut/run-in-capsule ctx ["true"] short-bound-ms))))))
