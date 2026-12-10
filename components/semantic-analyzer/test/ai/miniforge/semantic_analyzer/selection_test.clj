;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.selection-test
  "Tests for behavioral-rule and file selection."
  (:require
   [clojure.java.io :as io]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.semantic-analyzer.selection :as sut]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; File selection
;; ============================================================================
(defn- ^{:stratum 0} scoped
  "A rule whose :rule/applies-to is `applies-to`."
  [applies-to]
  {:rule/id :r :rule/applies-to applies-to})

(deftest ^{:stratum 0} select-files-for-rule-test
  (testing "selects files matching rule globs from current repo"
    (let [rule   {:rule/applies-to {:file-globs ["**/*.clj"]}}
          files  (sut/select-files-for-rule "." rule)]
      (is (seq files))
      (is (every? #(.endsWith (.getName %) ".clj") files)))))

(deftest ^{:stratum 0} relativize-test
  (testing "a nested file → its '/'-delimited path under the root, whatever the platform separator"
    (is (= "src/ai/core.clj"
           (sut/relativize "repo" (io/file "repo" "src" "ai" "core.clj"))))))

;; ============================================================================
;; Behavioral rule filtering
;; ============================================================================
(deftest ^{:stratum 0} behavioral-rules-test
  (testing "filters to rules with knowledge-content"
    (let [rules [{:rule/id :a :rule/knowledge-content "Has content"}
                 {:rule/id :b}
                 {:rule/id :c :rule/knowledge-content "Also has content"}]]
      (is (= 2 (count (sut/behavioral-rules rules))))
      (is (= #{:a :c} (set (map :rule/id (sut/behavioral-rules rules)))))))

  (testing "returns empty for no behavioral rules"
    (is (= [] (sut/behavioral-rules [{:rule/id :x}]))))

  (testing "returns empty for empty input"
    (is (= [] (sut/behavioral-rules [])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} in-rule-scope-test
  (testing "matches Clojure globs"
    (is (true? (sut/in-rule-scope? (scoped {:file-globs ["**/*.clj"]}) "src/core.clj"))))

  (testing "rejects non-matching extensions"
    (is (false? (sut/in-rule-scope? (scoped {:file-globs ["**/*.clj"]}) "src/core.py"))))

  (testing "matches nested directory patterns"
    (is (true? (sut/in-rule-scope? (scoped {:file-globs ["**/*.clj"]})
                                   "components/foo/src/bar.clj"))))

  (testing "an exclude glob removes a file the include globs match"
    (let [rule (scoped {:file-globs ["**/*.clj"] :exclude-globs ["**/fixtures/**"]})]
      (is (false? (sut/in-rule-scope? rule "test/fixtures/bar.clj")))
      (is (true? (sut/in-rule-scope? rule "test/unit/bar.clj")))
      (testing "including a directory at the repo root"
        (is (false? (sut/in-rule-scope? rule "fixtures/bar.clj"))))))

  (testing "a rule with no file globs covers root-level files"
    (is (true? (sut/in-rule-scope? (scoped nil) "deps.edn")))
    (is (true? (sut/in-rule-scope? (scoped {}) "build.clj"))))

  (testing "a rule with no file globs still honours its exclude globs"
    (let [rule (scoped {:exclude-globs ["docs/**"]})]
      (is (false? (sut/in-rule-scope? rule "docs/readme.md")))
      (is (true? (sut/in-rule-scope? rule "src/core.clj"))))))
