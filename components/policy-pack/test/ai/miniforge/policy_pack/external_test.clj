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
(ns ai.miniforge.policy-pack.external-test
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.policy-pack.external :as external]
   [ai.miniforge.policy-pack.external.diff :as diff]
   [ai.miniforge.policy-pack.builders :as builders]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} todo-marker
  "The text the TODO rule scans for. `todo-pr-diff` adds one line holding it."
  "TODO")

(def ^{:stratum 0 :private true} todo-rule-id
  "The TODO rule's id. Each violation it finds names this id."
  :no-todo)

(def ^{:stratum 0 :private true} todo-rule-severity
  "The TODO rule's severity. Each violation it finds carries it, and the
   summary counts the violation under it."
  :low)

(def ^{:stratum 0 :private true} todo-rule-category
  "The TODO rule's Dewey category. The verdict does not read a rule's
   category, so any category gives the same verdict."
  "800")

(def ^{:stratum 0 :private true} todo-message
  "The message of the TODO rule's warn and hard-halt enforcements."
  "Found TODO")

(def ^{:stratum 0 :private true} todo-pr-diff
  "A PR that adds one line holding `todo-marker`, so the TODO rule finds one
   violation."
  "diff --git a/test.py b/test.py\n--- a/test.py\n+++ b/test.py\n@@ -1 +1,2 @@\n+# TODO: fix this\n")

;; ============================================================================
;; Diff parsing tests
;; ============================================================================
(deftest ^{:stratum 0} parse-pr-diff-test
  (testing "parses single-file diff"
    (let [diff-content "diff --git a/main.tf b/main.tf\n--- a/main.tf\n+++ b/main.tf\n@@ -1,3 +1,4 @@\n resource \"aws_vpc\" \"main\" {\n+  enable_dns = true\n   cidr_block = var.vpc_cidr\n }"
          result (diff/parse-pr-diff diff-content)]
      (is (= 1 (count result)))
      (is (= "main.tf" (:artifact/path (first result))))
      (is (string? (:artifact/content (first result))))
      (is (string? (:artifact/diff (first result))))))

  (testing "parses multi-file diff"
    (let [diff-content (str "diff --git a/a.tf b/a.tf\n--- a/a.tf\n+++ b/a.tf\n@@ -1 +1,2 @@\n+added line\n"
                            "diff --git a/b.tf b/b.tf\n--- a/b.tf\n+++ b/b.tf\n@@ -1 +1,2 @@\n+another line\n")
          result (diff/parse-pr-diff diff-content)]
      (is (= 2 (count result)))
      (is (= "a.tf" (:artifact/path (first result))))
      (is (= "b.tf" (:artifact/path (second result))))))

  (testing "an existing file's added lines are partial content; a new file's are whole"
    (let [[edited]  (diff/parse-pr-diff "diff --git a/a.sh b/a.sh\n--- a/a.sh\n+++ b/a.sh\n@@ -1 +1 @@\n-#!/bin/sh\n+#!/bin/bash\n")
          [created] (diff/parse-pr-diff "diff --git a/b.sh b/b.sh\nnew file mode 100755\n--- /dev/null\n+++ b/b.sh\n@@ -0,0 +1 @@\n+#!/bin/bash\n")]
      (is (true? (:artifact/partial-content? edited)))
      (is (nil? (:artifact/partial-content? created)))))

  (testing "a removed line reading like a new-file header does not make the file new"
    (let [[edited] (diff/parse-pr-diff "diff --git a/c.txt b/c.txt\n--- a/c.txt\n+++ b/c.txt\n@@ -1,2 +1 @@\n--- /dev/null\n keep\n")]
      (is (true? (:artifact/partial-content? edited)))))

  (testing "returns nil for blank input"
    (is (nil? (diff/parse-pr-diff "")))
    (is (nil? (diff/parse-pr-diff nil)))))

;; ============================================================================
;; Report structure tests
;; ============================================================================
(deftest ^{:stratum 0} report-structure-test
  (testing "report has all required keys"
    (let [pack (builders/create-pack "test" "Test" "desc" "author")
          result (external/evaluate-external-pr pack {:diff ""})]
      (is (boolean? (:evaluation/passed? result)))
      (is (vector? (:evaluation/violations result)))
      (is (map? (:evaluation/summary result)))
      (is (int? (:evaluation/artifacts-checked result)))
      (is (vector? (:evaluation/packs-applied result)))))

  (testing "no diff yields no violations"
    (let [pack (builders/create-pack "test" "Test" "desc" "author")
          result (external/evaluate-external-pr pack {:diff ""})]
      (is (true? (:evaluation/passed? result)))
      (is (empty? (:evaluation/violations result)))
      (is (= 0 (:evaluation/artifacts-checked result))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} todo-pr-evaluation
  [enforcement]
  (let [detection (builders/content-scan-detection todo-marker)
        rule (builders/create-rule todo-rule-id "No TODOs" "desc" todo-rule-severity todo-rule-category detection enforcement)
        pack (builders/create-pack "test" "Test" "desc" "author" :rules [rule])]
    (external/evaluate-external-pr pack {:diff todo-pr-diff})))

;------------------------------------------------------------------------------ Layer 2

;; ============================================================================
;; Read-only mode tests
;; ============================================================================
(deftest ^{:stratum 2} evaluate-external-pr-read-only-test
  (testing "evaluation runs in read-only mode"
    (let [result (todo-pr-evaluation (builders/warn-enforcement todo-message))]
      (is (map? result))
      (is (contains? result :evaluation/passed?))
      (is (contains? result :evaluation/violations))
      (is (contains? result :evaluation/summary)))))

;; ============================================================================
;; Severity grouping tests
;; ============================================================================
(deftest ^{:stratum 2} evaluation-summary-test
  (testing "summary groups by severity"
    (let [summary (:evaluation/summary (todo-pr-evaluation (builders/warn-enforcement todo-message)))]
      (is (contains? summary :critical))
      (is (contains? summary :high))
      (is (contains? summary :medium))
      (is (contains? summary :low))
      (is (contains? summary :info))
      (is (contains? summary :total))))
  (testing "given a PR that breaks the TODO rule once → the summary counts one violation at the rule's severity"
    (let [summary (:evaluation/summary (todo-pr-evaluation (builders/warn-enforcement todo-message)))]
      (is (= 1 (get summary todo-rule-severity)))
      (is (= 1 (:total summary))))))

;; ============================================================================
;; Finding tests
;; ============================================================================
(deftest ^{:stratum 2} test-violations-are-findings
  (testing "given a PR that breaks the TODO rule → its violation names the rule, severity, message and file"
    (let [[violation] (:evaluation/violations (todo-pr-evaluation (builders/warn-enforcement todo-message)))
          path (:artifact/path (first (diff/parse-pr-diff todo-pr-diff)))]
      (is (= {:rule-id       todo-rule-id
              :severity      todo-rule-severity
              :message       todo-message
              :artifact-path path}
             (select-keys violation [:rule-id :severity :message :artifact-path])))))
  (testing "given the same PR twice → the same evaluation"
    (let [enforcement (builders/warn-enforcement todo-message)]
      (is (= (todo-pr-evaluation enforcement) (todo-pr-evaluation enforcement))))))

;; ============================================================================
;; Verdict tests
;; ============================================================================
(deftest ^{:stratum 2} test-evaluation-verdict-follows-enforcement
  (testing "given a PR that breaks a require-approval rule → the evaluation fails"
    (is (false? (:evaluation/passed? (todo-pr-evaluation (builders/approval-enforcement "Needs approval" [:human]))))))
  (testing "given a PR that breaks a hard-halt rule → the evaluation fails"
    (is (false? (:evaluation/passed? (todo-pr-evaluation (builders/halt-enforcement todo-message))))))
  (testing "given a PR that breaks only a warn rule → the evaluation passes"
    (is (true? (:evaluation/passed? (todo-pr-evaluation (builders/warn-enforcement todo-message)))))))
