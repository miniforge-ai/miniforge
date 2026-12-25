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
  "Which spec `bb dogfood` runs, and how the command it prints quotes
   each value."
  (:require
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]
   [dogfood-command :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private named-spec "work/a.spec.edn")

(def ^{:stratum 0} ^:private other-spec "work/b.spec.edn")

(deftest ^{:stratum 0} ^:integration test-default-spec-exists-in-the-repo
  (testing "given no arguments → the default spec is a file in the repo"
    (is (fs/exists? (sut/resolve-spec-path [])))))

(deftest ^{:stratum 0} test-shell-quoting-keeps-a-value-one-word
  (testing "given a value with a space → it is wrapped in single quotes"
    (is (= "'work/a b.spec.edn'" (sut/shell-single-quote "work/a b.spec.edn"))))
  (testing "given a single quote in the value → the quoting closes, the quote is escaped, and the quoting reopens"
    (is (= "'it'\\''s'" (sut/shell-single-quote "it's")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-first-argument-names-the-spec
  (testing "given two spec paths → the first is the spec"
    (is (= named-spec (sut/resolve-spec-path [named-spec other-spec])))))
