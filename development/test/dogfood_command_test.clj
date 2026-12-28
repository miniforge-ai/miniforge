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
(ns dogfood-command-test
  "Which spec `bb dogfood` runs, which run flags it passes on and in
   what order, the `--backend` value it reads from them, and how the
   command it prints quotes each value."
  (:require
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]
   [dogfood-command :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private named-spec "work/a.spec.edn")

(def ^{:stratum 0} ^:private no-pr-flag "--no-pr")

(def ^{:stratum 0} ^:private backend-flag "--backend")

(def ^{:stratum 0} ^:private short-backend-flag "-b")

(def ^{:stratum 0} ^:private claude-name "claude")

(def ^{:stratum 0} ^:private codex-name "codex")

(def ^{:stratum 0} ^:private codex-keyword-text ":codex")

(def ^{:stratum 0} ^:private true-text
  "`true` as a word on the command line, the value a boolean flag takes."
  "true")

(def ^{:stratum 0} ^:private nil-text
  "`nil` as a word on the command line. babashka.cli reads it as nil unless
   the option coerces it."
  "nil")

(def ^{:stratum 0} ^:private run-prefix ["bb" "miniforge" "run"])

(deftest ^{:stratum 0} ^:integration test-default-spec-exists-in-the-repo
  (testing "given no arguments → the default spec is a file in the repo"
    (is (fs/exists? (:spec-path (sut/split-args []))))))

(deftest ^{:stratum 0} test-shell-quoting-keeps-a-value-one-word
  (testing "given a value with a space → it is wrapped in single quotes"
    (is (= "'work/a b.spec.edn'" (sut/shell-single-quote "work/a b.spec.edn"))))
  (testing "given a single quote in the value → the quoting closes, the quote is escaped, and the quoting reopens"
    (is (= "'it'\\''s'" (sut/shell-single-quote "it's")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-arguments-after-the-spec-are-run-flags
  (testing "given a spec path and run flags → the spec path, and the flags in their order"
    (is (= {:spec-path named-spec :run-flags [no-pr-flag backend-flag claude-name]}
           (sut/split-args [named-spec no-pr-flag backend-flag claude-name]))))
  (testing "given only a spec path → no run flags"
    (is (= [] (:run-flags (sut/split-args [named-spec])))))
  (testing "given no arguments → no run flags"
    (is (= [] (:run-flags (sut/split-args []))))))

(deftest ^{:stratum 1} test-run-command-puts-the-flags-after-the-spec
  (testing "given run flags → they follow the spec path"
    (is (= (conj run-prefix named-spec no-pr-flag)
           (sut/run-command identity named-spec [no-pr-flag]))))
  (testing "given a quoting fn → it quotes the spec path and each flag, not the command words"
    (is (= (conj run-prefix
                 (sut/shell-single-quote named-spec)
                 (sut/shell-single-quote no-pr-flag))
           (sut/run-command sut/shell-single-quote named-spec [no-pr-flag])))))

(deftest ^{:stratum 1} test-backend-flag-names-the-backend
  (testing "given --backend, -b or --backend= with a name → that name's keyword"
    (is (= (keyword claude-name) (sut/flag-backend named-spec [no-pr-flag backend-flag claude-name])))
    (is (= (keyword claude-name) (sut/flag-backend named-spec [short-backend-flag claude-name])))
    (is (= (keyword claude-name) (sut/flag-backend named-spec [(str backend-flag "=" claude-name)]))))
  (testing "given a name written as a keyword → the keyword"
    (is (= (keyword codex-name) (sut/flag-backend named-spec [backend-flag codex-keyword-text]))))
  (testing "given a boolean flag with its value before it → the backend, as the run reads it"
    (is (= (keyword claude-name)
           (sut/flag-backend named-spec [no-pr-flag true-text backend-flag claude-name]))))
  (testing "given nil written as the backend → the keyword :nil the run gets, not an absent flag"
    (is (= (keyword nil-text) (sut/flag-backend named-spec [backend-flag nil-text]))))
  (testing "given no backend flag → nil"
    (is (nil? (sut/flag-backend named-spec [no-pr-flag]))))
  (testing "given a backend flag with no value → the missing-value error the run refuses it with"
    (is (thrown? clojure.lang.ExceptionInfo (sut/flag-backend named-spec [backend-flag])))))
