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
(ns ai.miniforge.gate.git-change-run-test
  "git-change/run under its deadline, with the process runner and the
   executor stubbed: every call, on the host or in the capsule, gets the
   configured deadline; a call that does not exit reads as nil; and an
   interrupted thread starts nothing and keeps its flag. stale-references'
   repo/git runs through it. The miniforge project's
   git-change-interrupt-integration-test runs gates over real
   repositories."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-change-config :as git-config]
            [ai.miniforge.gate.git-fixtures :refer [on-thread]]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private configured-ms
  "A deadline no default has, so the tests see where it came from."
  4321)

(def ^{:stratum 0} ^:private host
  "A local-run context: a worktree path, no executor."
  {:execution/worktree-path "/w"})

(def ^{:stratum 0} ^:private exited
  "A host result for a command that exited 0 printing \"host\"."
  {:outcome :exited :exit 0 :out "host"})

(defn- ^{:stratum 0} recording
  "A stand-in for `subprocess/run-bounded` that records [argv opts] in SEEN
   and returns RESULT."
  [seen result]
  (fn [argv opts]
    (swap! seen conj [argv opts])
    result))

(defn- ^{:stratum 0} capsule
  "A governed-run context whose executor answers every command with RESULT
   and records the opts it was given in SEEN."
  [seen result]
  {:execution/execute-fn      (fn [_executor _env-id _cmd opts]
                                (swap! seen conj opts)
                                result)
   :execution/capsule-workdir "/workspace"})

(defn- ^{:stratum 0} throw-interrupted
  "An executor that throws what an interrupted wait throws."
  [& _]
  (throw (InterruptedException.)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} every-call-gets-the-configured-deadline-test
  (let [seen (atom [])]
    (with-redefs [git-config/timeout-ms  configured-ms
                  subprocess/run-bounded (recording seen exited)]
      (is (= "host" (git-change/run (assoc host :execution/git-env {"A" "1"}) ["git" "status"])))
      (is (= "capsule" (git-change/run (capsule seen {:ok? true :data {:exit-code 0 :stdout "capsule"}})
                                       ["git" "status"]))))
    (is (= [[["git" "status"] {:timeout-ms configured-ms :dir "/w" :env {"A" "1"}}]
            {:timeout-ms configured-ms :workdir "/workspace"}]
           @seen))))

(deftest ^{:stratum 1} a-call-that-does-not-exit-reads-as-nil-test
  (testing "given a host call ended by the deadline, the capture limit or an interrupt, or not started → nil"
    (doseq [result [{:outcome :timed-out :out "partial"} {:outcome :overflowed :out "y\n"}
                    {:outcome :interrupted :out ""} {:outcome :not-started}]]
      (with-redefs [subprocess/run-bounded (constantly result)]
        (is (nil? (git-change/run host ["git" "status"])) (pr-str result)))))
  (testing "given a capsule result the executor marks timed out, whatever its exit → nil"
    (doseq [result [{:ok? true :timed-out? true :data {:exit-code 0 :stdout "x"}}
                    {:ok? true :data {:exit-code 0 :stdout "x" :timed-out? true}}]]
      (is (nil? (git-change/run (capsule (atom []) result) ["git" "status"])) (pr-str result)))))

(deftest ^{:stratum 1} an-interrupted-thread-starts-nothing-test
  (let [seen (atom [])]
    (with-redefs [subprocess/run-bounded (recording seen exited)]
      (is (= [nil true] (on-thread true #(git-change/run host ["git" "status"]))))
      (is (= [nil true] (on-thread true #(git-change/run (capsule seen {:ok? true :data {:exit-code 0}})
                                                         ["git" "status"])))))
    (is (empty? @seen) "no command was started, on the host or in the capsule")))

(deftest ^{:stratum 1} an-interrupt-the-executor-throws-keeps-the-flag-test
  (is (= [nil true] (on-thread false #(git-change/run {:execution/execute-fn throw-interrupted} ["git" "status"])))))

(deftest ^{:stratum 1} stale-references-git-runs-under-the-deadline-test
  (testing "given a git call of the stale-references gate → git-change/run runs it, in this process's directory"
    (let [seen (atom [])]
      (with-redefs [git-config/timeout-ms  configured-ms
                    subprocess/run-bounded (recording seen exited)]
        (is (= "host" (repo/git "/w" "rev-parse" "--git-dir"))))
      (is (= [[["git" "-C" "/w" "rev-parse" "--git-dir"] {:timeout-ms configured-ms}]] @seen)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
