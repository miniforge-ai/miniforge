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
(ns ai.miniforge.gate.load-test
  "The registered :load gate runs nothing for a change without Clojure
   source, and in a governed run hands its load command to the executor
   and fails with the JVM's error. No process starts here; the real
   `clojure` runs are in projects/miniforge's load-integration-test."
  (:require [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.load.execution :as execution]
            [ai.miniforge.gate.load.program :as program]
            [ai.miniforge.gate.load.run :as run]
            [ai.miniforge.gate.messages :as messages]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private caller-path "src/demo/caller.clj")

(def ^{:stratum 0} ^:private load-error
  "stderr of a JVM whose required namespace calls a var its dependency lacks."
  "Syntax error compiling at (demo/caller.clj:3:15).\nNo such var: dep/absent\n")

(defn- ^{:stratum 0} written-file
  "A :code/files entry as the implement artifact collector writes it."
  [path action]
  {:path path :content "(ns demo.caller)\n" :action action})

(defn- ^{:stratum 0} answering-executor
  "An :execution/execute-fn that records each command in CALLS and answers
   with RESULT, shaped as dag-executor's execute! answers."
  [calls result]
  (fn [_executor _env-id command _opts]
    (swap! calls conj command)
    result))

(defn- ^{:stratum 0} no-clojure-outcome
  "A run outcome of the load script whose `sh` found no `clojure`."
  []
  {:exit program/no-clojure-exit-code
   :out  (str (pr-str program/no-clojure-report) "\n")
   :err  ""})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} no-clojure-file-runs-nothing-test
  (testing "given a change with no .clj/.cljc file → passes without running a JVM"
    (let [refuse (fn [& _] (throw (ex-info "the load check ran" {})))
          result (gate/check-gate :load
                                  {:code/files [(written-file "README.md" :modify)]}
                                  {:execution/execute-fn refuse})]
      (is (true? (:passed? result))))))

(deftest ^{:stratum 1} governed-load-failure-fails-the-gate-test
  (testing "given an executor whose JVM fails to load the written namespace → one run naming it, and the gate fails"
    (let [calls  (atom [])
          answer {:ok? false :data {:exit-code 1 :stdout "" :stderr load-error}}
          result (gate/check-gate :load
                                  {:code/files [(written-file caller-path :create)]}
                                  {:execution/execute-fn (answering-executor calls answer)})]
      (is (= 1 (count @calls)))
      (is (str/includes? (first @calls) caller-path))
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent")))))

(deftest ^{:stratum 1} host-without-a-load-command-skips-test
  (testing "given a host whose PATH has no `sh` → names `sh`; with one → nil"
    (is (= "sh" (execution/missing-host-command (constantly nil))))
    (is (nil? (execution/missing-host-command #(when (= "sh" %) "/bin/sh")))))
  (testing "given a host run where `sh` is not on PATH → passes with a skip warning naming it"
    (with-redefs [fs/which (constantly nil)]
      (let [result (gate/check-gate :load
                                    {:code/files [(written-file caller-path :create)]}
                                    {:execution/worktree-path "."})]
        (is (true? (:passed? result)))
        (is (= [:load-skipped] (mapv :type (:warnings result))))
        (is (str/includes? (-> result :warnings first :message) "`sh`")))))
  (testing "given a host run whose PATH lookup finds `sh` but no `clojure`, as Windows' lookup misses an extension-less script → the load still runs"
    (let [calls (atom [])]
      (with-redefs [fs/which        #(when (= "sh" %) "/bin/sh")
                    run/run-on-host (fn [_ctx command _bound-ms]
                                      (swap! calls conj command)
                                      {:exit 1 :out "" :err load-error})]
        (let [result (gate/check-gate :load
                                      {:code/files [(written-file caller-path :create)]}
                                      {:execution/worktree-path "."})]
          (is (= 1 (count @calls)))
          (is (false? (:passed? result)))))))
  (testing "given a host run whose `sh` finds no `clojure` → passes with a skip warning naming it"
    (with-redefs [fs/which        (constantly "/bin/sh")
                  run/run-on-host (constantly (no-clojure-outcome))]
      (let [result (gate/check-gate :load
                                    {:code/files [(written-file caller-path :create)]}
                                    {:execution/worktree-path "."})]
        (is (true? (:passed? result)))
        (is (= [:load-skipped] (mapv :type (:warnings result))))
        (is (str/includes? (-> result :warnings first :message) "`clojure`")))))
  (testing "given a governed run whose capsule `sh` finds no `clojure` → fails, saying so"
    (let [{:keys [exit out]} (no-clojure-outcome)
          answer {:ok? true :data {:exit-code exit :stdout out :stderr ""}}
          result (gate/check-gate :load
                                  {:code/files [(written-file caller-path :create)]}
                                  {:execution/execute-fn (answering-executor (atom []) answer)})]
      (is (false? (:passed? result)))
      (is (= (messages/t :load/no-clojure) (-> result :errors first :message)))))
  (testing "given a governed run on a host without `sh` → the executor still runs the load"
    (with-redefs [fs/which (constantly nil)]
      (let [calls  (atom [])
            answer {:ok? true :data {:exit-code 1 :stdout "" :stderr load-error}}
            result (gate/check-gate :load
                                    {:code/files [(written-file caller-path :create)]}
                                    {:execution/execute-fn (answering-executor calls answer)})]
        (is (= 1 (count @calls)))
        (is (false? (:passed? result)))))))
