;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.prompts-test
  "Tests for judge prompt construction."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.semantic-analyzer.prompts :as sut]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} build-judge-prompt-test
  (testing "produces system and user prompts with interpolated values"
    (let [rule   {:rule/title "Stratified Design"
                  :rule/description "Enforce one-way dependencies"
                  :rule/knowledge-content "# Stratified Design\n\nUse layers."}
          result (sut/build-judge-prompt rule "src/core.clj" "(defn foo [] 42)")]
      (is (string? (:system result)))
      (is (string? (:user result)))
      (is (.contains (:user result) "Stratified Design"))
      (is (.contains (:user result) "src/core.clj"))
      (is (.contains (:user result) "(defn foo [] 42)"))))

  (testing "both judges are asked to grade each violation"
    (doseq [{:keys [system]} [(sut/build-judge-prompt {} "f.clj" "code")
                              (sut/build-batched-prompt [{:rule/id :std/a}] "f.clj" "code")]]
      (is (.contains system ":grade    <:critical, :major or :minor>"))
      (is (.contains system "- :minor: worth noting but not worth holding the change for"))))

  (testing "both judges are asked for every place a rule is broken, not one example"
    (doseq [{:keys [system]} [(sut/build-judge-prompt {} "f.clj" "code")
                              (sut/build-batched-prompt [{:rule/id :std/a}] "f.clj" "code")]]
      (is (.contains system "Report every violation, one map per place"))
      (is (.contains system "return each place, not one example of it"))))

  (testing "both judges take a file's component from its path, not from a namespace"
    (doseq [{:keys [system]} [(sut/build-judge-prompt {} "f.clj" "code")
                              (sut/build-batched-prompt [{:rule/id :std/a}] "f.clj" "code")]]
      (is (.contains system "a file belongs to the component or base its path names"))
      (is (.contains system "or a keyword prefix does not name a component"))
      (is (.contains system "that neither the file path nor the file content names"))))

  (testing "both judges call a public definition dead only when the file alone shows it"
    (doseq [{:keys [system]} [(sut/build-judge-prompt {} "f.clj" "code")
                              (sut/build-batched-prompt [{:rule/id :std/a}] "f.clj" "code")]]
      (is (.contains system "You see this one file, not the rest of the workspace."))
      (is (.contains system "may be used by another file you cannot see"))
      (is (.contains system "a private definition the file never uses"))))

  (testing "handles missing rule fields gracefully"
    (let [result (sut/build-judge-prompt {} "f.clj" "code")]
      (is (string? (:system result)))
      (is (string? (:user result))))))
