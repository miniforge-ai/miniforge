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
(ns ai.miniforge.gate.lint.capsule-test
  "What an executor's answer says about a linter's run: the command line is
   run by a real `sh`, and an answer the runtime gave instead of the linter
   is a stand-in."
  (:require [ai.miniforge.gate.lint.capsule :as sut]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} token
  "The token of the call each test looks at."
  "5f0c2f6e-3a0b-4a44-9d4e-0d6c1d1a7b11")

(def ^{:stratum 0} other-token
  "The token of some other call."
  "a1f7c0de-7c1b-4b0e-8a55-3c2f9e6d4b22")

(defn ^{:stratum 0} answer
  "An executor's answer: CODE, with ERR on stderr."
  [code err]
  {:ok? true :data {:exit-code code :stdout "" :stderr err}})

(defn ^{:stratum 0} plain-file
  "The path of a new file that is not executable."
  []
  (let [dir (Files/createTempDirectory "lint-capsule" (make-array FileAttribute 0))]
    (str (doto (io/file (str dir) "lint.sh") (spit "exit 0\n")))))

(defn ^{:stratum 0} while-interrupted
  "F's value, called with this thread's interrupt flag set and cleared after."
  [f]
  (try
    (.interrupt (Thread/currentThread))
    (f)
    (finally (Thread/interrupted))))

(deftest ^{:stratum 0} test-an-executor-that-throws-ran-no-linter
  (testing "given an executor that throws → not started, with its message"
    (let [ctx {:execution/execute-fn (fn [& _] (throw (ex-info "connection refused" {})))}
          run (sut/run-bounded ctx ["true"] 1000)]
      (is (= [:not-started "connection refused"] ((juxt :outcome :err) run))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} in-shell
  "The outcome of ARGV run by `sh` as a capsule runs it."
  [argv]
  (let [{:keys [exit out err]} (shell/sh "sh" "-c" (sut/command-line token argv))]
    (sut/outcome token (assoc-in (answer exit err) [:data :stdout] out))))

(deftest ^{:stratum 1} test-an-answer-the-linter-did-not-give-is-not-a-finding
  (doseq [[given expected result]
          [["the runtime's own exit code" :not-started (answer 1 "Error: no such container")]
           ["exit 0 without the linter's end" :not-started (answer 0 "")]
           ["a refusal that quotes the command line" :not-started
            (answer 126 (str "exec failed: " (sut/command-line token ["x"])))]
           ["the end of another call's linter" :not-started (answer 1 (sut/ended-line other-token 1))]
           ["no exit code" :not-started {:ok? false :error {:message "pod not found"}}]
           ["output past the capture limit" :overflowed
            (assoc (answer subprocess/output-limit-exit-code "too much") :output-limit? true)]
           ["the runtime's own exit with the output-limit code" :not-started
            (answer subprocess/output-limit-exit-code "Error: broken pipe")]
           ["a stop at the deadline" :timed-out (assoc (answer 124 "") :timed-out? true)]]]
    (testing (str "given " given " → " expected)
      (is (= expected (:outcome (sut/outcome token result))))))
  (testing "given no exit code → the executor's reason is kept"
    (is (= "pod not found" (:err (sut/outcome token {:ok? false :error {:message "pod not found"}}))))))

(deftest ^{:stratum 1} test-an-interrupted-call-is-interrupted
  (testing "given an interrupt before the linter ended → interrupted"
    (is (= :interrupted (:outcome (while-interrupted #(sut/outcome token (answer 130 "")))))))
  (testing "given an interrupt after the linter ended → its own exit"
    (is (= :exited (:outcome (while-interrupted #(sut/outcome token (answer 1 (sut/ended-line token 1)))))))))

(deftest ^{:stratum 1} test-what-the-runtime-did-after-the-linter-ended-does-not-count
  (doseq [[given result]
          [["a runtime that then fails" (answer 1 (str (sut/ended-line token 0) "error: stream closed"))]
           ["a call that then runs into its deadline" (assoc (answer 124 (sut/ended-line token 0)) :timed-out? true)]]]
    (testing (str "given a linter that passed and " given " → the linter's exit 0")
      (is (= [:exited 0] ((juxt :outcome :exit) (sut/outcome token result)))))))

(deftest ^{:stratum 1} test-a-call-the-executor-ended-has-the-output-it-had-read
  (let [ending (fn [stderr] (sut/outcome token (assoc (answer 124 "timed out") :timed-out? true
                                                      :captured {:stdout "a.clj:1: bad" :stderr stderr})))]
    (testing "given a linter that ended before the runtime stalled → its exit and findings"
      (is (= {:outcome :exited :exit 1 :out "a.clj:1: bad" :err "\n"} (ending (sut/ended-line token 1)))))
    (testing "given a linter that had not ended → timed out, with what it had printed"
      (is (= {:outcome :timed-out :out "a.clj:1: bad" :err "slow"} (ending "slow"))))))

(deftest ^{:stratum 1} test-only-this-call-s-line-is-removed
  (testing "given a linter that prints another call's line → it stays in the output"
    (let [printed (sut/ended-line other-token 0)]
      (is (= [1 (str printed "\n")]
             ((juxt :exit :err) (sut/outcome token (answer 1 (str printed (sut/ended-line token 1))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-linter-that-ended-keeps-its-exit-code-and-output
  (doseq [code [0 124 127 subprocess/output-limit-exit-code]]
    (testing (str "given a linter that exits " code " → that code is its own")
      (let [run (in-shell ["sh" "-c" (str "echo finding; echo note >&2; exit " code)])]
        (is (= [:exited code] ((juxt :outcome :exit) run)))
        (is (= ["finding" "note"] (map str/trim ((juxt :out :err) run)))
            "without the line that says it ended")))))

(deftest ^{:stratum 2} test-a-program-the-shell-cannot-start-is-not-a-finding
  (doseq [[given program] [["a program that is not installed" "miniforge-no-such-linter"]
                           ["a program named like the line" (str "miniforge-no-such" (sut/ended-line other-token 0))]
                           ["a file that is not executable" (plain-file)]]]
    (testing (str "given " given " → not started, with the shell's reason")
      (let [run (in-shell [program "src/a.clj"])]
        (is (= :not-started (:outcome run)))
        (is (str/includes? (:err run) program))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.gate.lint.capsule-test))
