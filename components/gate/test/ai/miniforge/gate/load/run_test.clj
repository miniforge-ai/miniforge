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
  "In a governed run a gate command goes through the executor in the
   capsule checkout. No process starts here; the host runs are in
   projects/miniforge's run-integration-test."
  (:require [ai.miniforge.gate.load.run :as sut]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private short-bound-ms
  "The bound handed to the executor."
  300)

(def ^{:stratum 0} ^:private supervisor-deadline-exit
  "The status dag-executor's in-capsule supervisor exits with when it stops
   a command at the deadline (its process/timeout-exit-code)."
  124)

(defn- ^{:stratum 0} recording-executor
  "An :execution/execute-fn that records each [command opts] in CALLS and
   answers with RESULT, shaped as dag-executor's execute! answers."
  [calls result]
  (fn [_executor _env-id command opts]
    (swap! calls conj [command opts])
    result))

;------------------------------------------------------------------------------ Layer 1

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
  (testing "given an executor error with no streams → its message as stderr"
    (let [answer {:ok? false :error {:code :exec-failed :message "container is gone"}}
          ctx    {:execution/execute-fn (recording-executor (atom []) answer)}]
      (is (= {:exit 1 :out "" :err "container is gone" :timed-out? false}
             (sut/run-in-capsule ctx ["true"] short-bound-ms)))))
  (testing "given the executor reports a timeout → timed out"
    (let [ctx {:execution/execute-fn (recording-executor (atom []) {:ok? false :timed-out? true})}]
      (is (:timed-out? (sut/run-in-capsule ctx ["true"] short-bound-ms)))))
  (testing "given the executor's deadline status without a flag, as the OCI executor answers → timed out"
    (let [answer {:ok? true :data {:exit-code supervisor-deadline-exit :stdout "" :stderr "Downloading: clojure"}}
          ctx    {:execution/execute-fn (recording-executor (atom []) answer)}]
      (is (:timed-out? (sut/run-in-capsule ctx ["true"] short-bound-ms))))))
