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
(ns ai.miniforge.compliance-scanner.execute-test
  "Unit tests for execute-patch/patch-file-content (pure file-patching
   logic) and execute-pr-doc/build-pr-doc, build-pr-body (PR doc
   generation)."
  (:require [clojure.test   :refer [deftest testing is]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [ai.miniforge.compliance-scanner.execute :as execute]
            [ai.miniforge.compliance-scanner.execute-git :as git]
            [ai.miniforge.compliance-scanner.execute-patch :as patch]
            [ai.miniforge.compliance-scanner.execute-pr-doc :as pr-doc])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Fixtures
(def ^{:stratum 0} clojure-violation
  {:rule/id       :std/clojure
   :rule/category "210"
   :line          3
   :current       "(or (:timeout m) 5000)"
   :suggested     "(get m :timeout 5000)"
   :auto-fixable? true})

(def ^{:stratum 0} datever-violation
  {:rule/id       :std/datever
   :rule/category "730"
   :line          2
   :current       "1.2.3"
   :suggested     "1.2.3.0"
   :auto-fixable? true})

(def ^{:stratum 0} copyright-violation
  {:rule/id              :std/header-copyright
   :rule/category        "810"
   :line                 1
   :current              "(missing copyright header)"
   :suggested            nil
   :auto-fixable?        true
   :remediation-type     :prepend
   :remediation-template "<!--\n  Title: Miniforge.ai\n  Author: Christopher Lester (christopher@miniforge.ai)\n  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.\n-->"})

(deftest ^{:stratum 0} no-change-when-suggested-nil-and-not-copyright-test
  (testing "patch-file-content skips violations with nil suggested that aren't copyright"
    (let [content "original content\n"
          v       {:rule/id :std/clojure :line 1 :current "original content"
                   :suggested nil :auto-fixable? false}
          patched (:content (patch/patch-file-content content [v]))]
      (is (= content patched)
          "Content should be unchanged when suggested is nil and not copyright"))))

(deftest ^{:stratum 0} embedded-pattern-replaces-only-match-test
  (testing "patch-file-content replaces only the matched substring, not the whole line"
    (let [content  "  (let [state (keyword (str/lower-case (or (:state check) \"\")))]\n"
          v        {:rule/id       :std/clojure
                    :rule/category "210"
                    :line          1
                    :current       "(or (:state check) \"\")"
                    :suggested     "(get check :state \"\")"
                    :auto-fixable? true}
          patched  (:content (patch/patch-file-content content [v]))]
      (is (= "  (let [state (keyword (str/lower-case (get check :state \"\")))]\n" patched)
          "Only the matched (or ...) form should be replaced, preserving surrounding code"))))

(deftest ^{:stratum 0} column-places-the-replacement-test
  (testing "given a :column → the replacement goes there, not at the first occurrence"
    (let [v {:line 1 :column 5 :current "foo" :suggested "baz" :auto-fixable? true}]
      (is (= {:content "foo baz\n" :applied [v]}
             (patch/patch-file-content "foo foo\n" [v])))))
  (testing "given a :column where the line no longer holds :current → the line is left alone and the violation is not applied"
    (is (= {:content "foo bar\n" :applied []}
           (patch/patch-file-content
            "foo bar\n"
            [{:line 1 :column 5 :current "foo" :suggested "baz" :auto-fixable? true}]))))
  (testing "given two replacements on one line → both land, the later column first"
    (is (= "alpha-x beta-y\n"
           (:content (patch/patch-file-content
                      "alpha beta\n"
                      [{:line 1 :column 1 :current "alpha" :suggested "alpha-x" :auto-fixable? true}
                       {:line 1 :column 7 :current "beta" :suggested "beta-y" :auto-fixable? true}]))))))

(deftest ^{:stratum 0} skipped-patches-are-not-counted-as-fixed-test
  (let [repo  (str (Files/createTempDirectory "cs-patch-tasks" (make-array FileAttribute 0)))
        stale {:line 1 :column 5 :current "foo" :suggested "baz" :auto-fixable? true}
        fresh {:line 1 :column 1 :current "foo" :suggested "baz" :auto-fixable? true}]
    (spit (io/file repo "a.txt") "foo bar\n")
    (spit (io/file repo "b.txt") "foo bar\n")
    (try
      (testing "a file whose only patch is skipped is left out; a patched file lists only the patches that
                applied, and its text from before the patch"
        (is (= {:patched [{:file "b.txt" :violations [fresh] :original "foo bar\n"}] :refused [] :unrestored []}
               (with-redefs [git/in-head? (constantly true)]
                 (#'execute/patch-tasks! repo [{:task/file "a.txt" :task/violations [stale]}
                                               {:task/file "b.txt" :task/violations [stale fresh]}]))))
        (is (= ["foo bar\n" "baz bar\n"] (mapv #(slurp (io/file repo %)) ["a.txt" "b.txt"]))))
      (finally
        (run! io/delete-file (reverse (file-seq (io/file repo))))))))

(deftest ^{:stratum 0} empty-violations-returns-content-unchanged-test
  (testing "patch-file-content with empty violations returns content unchanged"
    (let [content "some content\n"]
      (is (= content (:content (patch/patch-file-content content [])))))))

;------------------------------------------------------------------------------ PR doc generation
(deftest ^{:stratum 0} build-pr-doc-contains-attribution-yaml
  (testing "PR doc includes YAML attribution block with rule metadata"
    (let [build-pr-doc #'pr-doc/build-pr-doc
          doc (build-pr-doc "fix/compliance-210-clojure-map-access" "210"
                            "Clojure Map Access"
                            ["components/foo/src/core.clj"]
                            2
                            [{:file "components/foo/src/core.clj" :line 10
                              :current "(or (:k m) nil)" :suggested "(get m :k nil)"}
                             {:file "components/foo/src/core.clj" :line 20
                              :current "(or (:v m) 0)" :suggested "(get m :v 0)"}])]
      (is (str/includes? doc "generated-by: miniforge-compliance-scanner"))
      (is (str/includes? doc "rule-id: 210"))
      (is (str/includes? doc "rule-title: \"Clojure Map Access\""))
      (is (str/includes? doc "fix-type: mechanical"))
      (is (str/includes? doc "violations-fixed: 2"))
      (is (str/includes? doc "files-changed: 1"))
      (is (str/includes? doc "**Branch:** `fix/compliance-210-clojure-map-access`"))
      (is (str/includes? doc "| `components/foo/src/core.clj` | 10")))))

(deftest ^{:stratum 0} build-pr-body-contains-attribution-yaml
  (testing "PR body includes YAML attribution block"
    (let [build-pr-body #'pr-doc/build-pr-body
          body (build-pr-body "210" "Clojure Map Access" 5 3
                              "docs/pull-requests/2026-04-07-fix-210-clojure-map-access.md")]
      (is (str/includes? body "generated-by: miniforge-compliance-scanner"))
      (is (str/includes? body "rule-id: 210"))
      (is (str/includes? body "violations-fixed: 5"))
      (is (str/includes? body "files-changed: 3"))
      (is (str/includes? body "docs/pull-requests/2026-04-07-fix-210-clojure-map-access.md")))))

(deftest ^{:stratum 0} prepend-honours-declared-type-for-any-rule-test
  (testing "any rule declaring :prepend is prepended, not just header-copyright"
    (let [content "# Doc\n"
          v       {:rule/id              :std/some-other-rule
                   :rule/category        "999"
                   :line                 1
                   :current              "(missing banner)"
                   :suggested            nil
                   :auto-fixable?        true
                   :remediation-type     :prepend
                   :remediation-template "<!-- banner -->"}
          patched (:content (patch/patch-file-content content [v]))]
      (is (str/starts-with? patched "<!-- banner -->")
          "declared :prepend governs regardless of rule id")
      (is (str/includes? patched "# Doc")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} applied-lists-only-the-violations-that-changed-the-content-test
  (testing "given :current missing from its line, a nil :suggested, and a line out of range → none is applied"
    (is (= [] (:applied (patch/patch-file-content
                         "alpha\n"
                         [{:line 1 :current "beta" :suggested "b"}
                          {:line 1 :current "alpha" :suggested nil}
                          {:line 9 :current "alpha" :suggested "a"}])))))
  (testing "given a prepend with a template → it is applied"
    (is (= [copyright-violation]
           (:applied (patch/patch-file-content "# Doc\n" [copyright-violation]))))))

;------------------------------------------------------------------------------ patch-file-content tests
(deftest ^{:stratum 1} line-replacement-applies-on-correct-line-test
  (testing "patch-file-content replaces :current with :suggested on the correct line"
    (let [content  "line1\nline2\n(or (:timeout m) 5000)\nline4\n"
          patched  (:content (patch/patch-file-content content [clojure-violation]))]
      (is (str/includes? patched "(get m :timeout 5000)")
          "Should contain the suggested replacement")
      (is (not (str/includes? patched "(or (:timeout m) 5000)"))
          "Should not contain the original text"))))

(deftest ^{:stratum 1} line-replacement-only-modifies-target-line-test
  (testing "patch-file-content leaves other lines untouched"
    (let [content  "line1\nline2\n(or (:timeout m) 5000)\nline4\n"
          patched  (:content (patch/patch-file-content content [clojure-violation]))
          lines    (str/split-lines patched)]
      (is (= "line1" (get lines 0)) "Line 1 unchanged")
      (is (= "line2" (get lines 1)) "Line 2 unchanged")
      (is (= "line4" (get lines 3)) "Line 4 unchanged"))))

(deftest ^{:stratum 1} trailing-newline-preserved-test
  (testing "patch-file-content preserves trailing newline"
    (let [content "(or (:timeout m) 5000)\n"
          v       (assoc clojure-violation :line 1)
          patched (:content (patch/patch-file-content content [v]))]
      (is (str/ends-with? patched "\n")
          "Trailing newline should be preserved"))))

(deftest ^{:stratum 1} no-trailing-newline-preserved-test
  (testing "patch-file-content preserves absence of trailing newline"
    (let [content "(or (:timeout m) 5000)"
          v       (assoc clojure-violation :line 1)
          patched (:content (patch/patch-file-content content [v]))]
      (is (not (str/ends-with? patched "\n"))
          "No trailing newline should not be added"))))

(deftest ^{:stratum 1} multiple-violations-same-file-applied-test
  (testing "patch-file-content applies multiple violations to the same file"
    (let [content  "line1\n1.2.3\n(or (:timeout m) 5000)\nline4\n"
          patched  (:content (patch/patch-file-content content [clojure-violation datever-violation]))]
      (is (str/includes? patched "1.2.3.0")    "DateVer fix applied")
      (is (str/includes? patched "(get m :timeout 5000)") "Clojure map access fix applied"))))

(deftest ^{:stratum 1} copyright-header-prepended-test
  (testing "patch-file-content prepends copyright header for missing-header violations"
    (let [content "# My Doc\n\nSome content.\n"
          patched (:content (patch/patch-file-content content [copyright-violation]))]
      (is (str/starts-with? patched "<!--")
          "Patched content should start with HTML comment")
      (is (str/includes? patched "Christopher Lester")
          "Copyright header should contain author name")
      (is (str/includes? patched "# My Doc")
          "Original content should be preserved after the header"))))

(deftest ^{:stratum 1} prepend-requires-declared-remediation-type-test
  (testing "a header-copyright violation is NOT prepended without a declared :prepend type"
    ;; `prepend-violation?` used to hardcode `:std/header-copyright` as a
    ;; prepend trigger, so this rule was patched as a prepend whatever its pack
    ;; declaration said. `project/header-copyright` (810) has since dropped
    ;; `type: prepend` for `strategy: manual`, because MDC frontmatter cannot
    ;; express its multi-line template (miniforge-standards#129). The rule id
    ;; must not resurrect the prepend on its own.
    (let [content  "# My Doc\n\nSome content.\n"
          v        (dissoc copyright-violation :remediation-type)
          patched  (:content (patch/patch-file-content content [v]))]
      (is (= content patched)
          "content must be untouched when no :prepend type is declared")
      (is (not (str/starts-with? patched "<!--"))
          "no header should be prepended off the rule id alone"))))

(deftest ^{:stratum 1} copyright-header-before-line-edits-test
  (testing "copyright prepend does not shift line indices for line-replacement violations"
    (let [content  "(or (:timeout m) 5000)\nline2\n"
          v-clj    (assoc clojure-violation :line 1)
          patched  (:content (patch/patch-file-content content [v-clj copyright-violation]))]
      (is (str/includes? patched "(get m :timeout 5000)")
          "Clojure fix should still be applied")
      (is (str/starts-with? patched "<!--")
          "Copyright header should be at the top"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.compliance-scanner.execute-test)
  :leave-this-here)
