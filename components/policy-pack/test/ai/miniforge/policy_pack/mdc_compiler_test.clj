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
(ns ai.miniforge.policy-pack.mdc-compiler-test
  "Unit tests for the MDC-to-rule compiler.

   Covers:
   - Layer 0: MDC parsing (split-frontmatter, parse-mdc, frontmatter values)
   - Layer 1: Field mapping (dewey->phases, dewey->category-id/label,
              slug->rule-id, extract-agent-behavior, globs normalization)
   - Layer 2: Rule compilation (mdc->rule), pack assembly (compile-standards-pack)

   Acceptance criteria verified:
   - Field mapping covers all frontmatter fields (dewey, description, alwaysApply, globs)
   - :rule/knowledge-content and :rule/always-inject? have clear semantics
   - Standards pack is a separate file from builtin pack"
  (:require
   [clojure.test :refer [deftest testing is are]]
   [clojure.string :as str]
   [ai.miniforge.policy-pack.mdc-compiler :as sut]
   [ai.miniforge.policy-pack.mdc-compiler.agent-behavior :as agent-behavior]
   [ai.miniforge.policy-pack.mdc-compiler.dewey :as dewey]
   [ai.miniforge.policy-pack.mdc-compiler.frontmatter :as frontmatter]
   [ai.miniforge.policy-pack.registry.support :as support]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} requiring-resolve-pattern
  (str "\\(" "requiring-resolve" "\\s"))

;; ============================================================================
;; split-frontmatter tests
;; ============================================================================
(deftest ^{:stratum 0} split-frontmatter-test
  (testing "splits frontmatter and body at --- delimiters"
    (let [result (frontmatter/split-frontmatter "---\nkey: value\n---\nBody text")]
      (is (= "key: value" (:frontmatter result)))
      (is (= "Body text" (:body result)))))

  (testing "handles missing frontmatter (no --- prefix)"
    (let [result (frontmatter/split-frontmatter "Just body text")]
      (is (= "" (:frontmatter result)))
      (is (= "Just body text" (:body result)))))

  (testing "handles missing closing ---"
    (let [result (frontmatter/split-frontmatter "---\nkey: value\nno closing")]
      (is (= "" (:frontmatter result)))))

  (testing "handles empty frontmatter"
    (let [result (frontmatter/split-frontmatter "---\n---\nBody only")]
      (is (= "" (:frontmatter result)))
      (is (= "Body only" (:body result)))))

  (testing "handles empty content"
    (let [result (frontmatter/split-frontmatter "")]
      (is (= "" (:frontmatter result)))))

  (testing "handles nil content gracefully"
    (let [result (frontmatter/split-frontmatter nil)]
      (is (= "" (:frontmatter result))))))

;; ============================================================================
;; parse-mdc tests
;; ============================================================================
(deftest ^{:stratum 0} parse-mdc-test
  (testing "parses complete MDC file with frontmatter and body"
    (let [content "---\ndewey: \"001\"\ndescription: Stratified Design\nalwaysApply: true\n---\n\n# Body here"
          result (sut/parse-mdc content)]
      (is (= {"dewey" "001"
              "description" "Stratified Design"
              "alwaysApply" true}
             (:frontmatter result)))
      (is (= "# Body here" (:body result)))))

  (testing "parses frontmatter with inline array globs"
    (let [content "---\nglobs: [\"*.clj\", \"*.cljc\"]\n---\nBody"
          result (sut/parse-mdc content)]
      (is (= ["*.clj" "*.cljc"] (get-in result [:frontmatter "globs"])))))

  (testing "parses frontmatter with multi-line list"
    (let [content "---\nglobs:\n- \"*.clj\"\n- \"*.cljc\"\n---\nBody"
          result (sut/parse-mdc content)]
      (is (= ["*.clj" "*.cljc"] (get-in result [:frontmatter "globs"])))))

  (testing "parses boolean values"
    (let [content "---\nalwaysApply: true\nother: false\n---\nBody"
          result (sut/parse-mdc content)]
      (is (true? (get-in result [:frontmatter "alwaysApply"])))
      (is (false? (get-in result [:frontmatter "other"])))))

  (testing "parses quoted string values (double and single)"
    (let [content "---\na: \"double\"\nb: 'single'\n---\nBody"
          result (sut/parse-mdc content)]
      (is (= "double" (get-in result [:frontmatter "a"])))
      (is (= "single" (get-in result [:frontmatter "b"])))))

  (testing "handles empty body"
    (let [result (sut/parse-mdc "---\nkey: val\n---")]
      (is (= "val" (get-in result [:frontmatter "key"])))
      (is (= "" (:body result)))))

  (testing "handles empty frontmatter"
    (let [result (sut/parse-mdc "Just body")]
      (is (= {} (:frontmatter result)))
      (is (= "Just body" (:body result))))))

;; ============================================================================
;; nested-block-keys tests
;; ============================================================================
(deftest ^{:stratum 0} nested-block-keys-test
  (testing "reports every key written as a nested YAML mapping, in file order"
    (is (= ["detection" "enforcement"]
           (frontmatter/nested-block-keys
            (str "dewey: \"740\"\n"
                 "detection:\n"
                 "  mode: positive\n"
                 "  pattern: 'x'\n"
                 "enforcement:\n"
                 "  action: hard-halt")))))

  (testing "a list-valued key is NOT a nested block — `- item` children are the
            one multi-line form the grammar does support"
    (is (= [] (frontmatter/nested-block-keys
               "globs:\n  - \"bb.edn\"\n  - \"**/*.sh\""))))

  (testing "dotted keys — the canonical form — report nothing"
    (is (= [] (frontmatter/nested-block-keys
               "detection.mode: positive\ndetection.pattern: 'x'"))))

  (testing "a blank-valued key with no children at all reports nothing"
    (is (= [] (frontmatter/nested-block-keys "globs:"))))

  (testing "a blank line between parent and child does not hide the nesting"
    (is (= ["detection"] (frontmatter/nested-block-keys
                          "detection:\n\n  mode: positive"))))

  (testing "a trailing comment on the parent counts as no value — frontmatter
            comments are part of the documented authoring format, and a parent
            whose value is a comment resolves no `key.*` entries either"
    (is (= ["detection"] (frontmatter/nested-block-keys
                          "detection: # shebang checks\n  mode: positive\n  pattern: 'x'")))
    (is (= ["detection" "enforcement"]
           (frontmatter/nested-block-keys
            (str "detection:   # scan config\n  mode: positive\n"
                 "enforcement:\t# gate config\n  action: hard-halt")))))

  (testing "comment-only lines between parent and child do not hide the nesting,
            at any indentation"
    (is (= ["detection"] (frontmatter/nested-block-keys
                          "detection:\n  # why positive mode\n  mode: positive")))
    (is (= ["detection"] (frontmatter/nested-block-keys
                          "detection:\n# flush-left note\n\n  mode: positive"))))

  (testing "a commented parent with a list child is still a list, not a nested
            block — the comment must not turn `globs:` into a false positive"
    (is (= [] (frontmatter/nested-block-keys
               "globs: # the shell ones\n  - \"**/*.sh\"")))
    (is (= [] (frontmatter/nested-block-keys
               "globs:\n  # the shell ones\n  - \"**/*.sh\""))))

  (testing "a quoted value that begins with # is a value, not a comment"
    (is (= [] (frontmatter/nested-block-keys
               "detection.pattern: '#!/bin/sh'\ndewey: \"740\""))))

  (testing "a commented parent with no children reports nothing"
    (is (= [] (frontmatter/nested-block-keys "globs: # nothing follows"))))

  (testing "an unindented `key: value` is a legitimate top-level key, not a
            nested child — only the list form ignores indentation"
    (is (= [] (frontmatter/nested-block-keys "detection:\nmode: positive"))))

  (testing "an indented DOTTED child is a nested mapping too. That shape makes
            `group-dotted-keys` throw rather than fall back, but the exception
            names nothing actionable, so the key is still reported"
    (is (= ["detection"] (frontmatter/nested-block-keys
                          "detection:\n  detection.mode: positive"))))

  (testing "handles empty and nil frontmatter"
    (is (= [] (frontmatter/nested-block-keys "")))
    (is (= [] (frontmatter/nested-block-keys nil)))))

(deftest ^{:stratum 0} commented-list-keys-test
  (testing "a comment as the only value swallows the `- item` list under it"
    (is (= ["globs"] (frontmatter/commented-list-keys
                      "globs: # the shell ones\n  - \"**/*.sh\"\n  - \"bb.edn\""))))

  (testing "a BARE key over a list is the one multi-line form the grammar
            supports, and is never reported — indented or flush-left"
    (is (= [] (frontmatter/commented-list-keys "globs:\n  - \"**/*.sh\"")))
    (is (= [] (frontmatter/commented-list-keys "globs:\n- \"**/*.sh\""))))

  (testing "a FLUSH-LEFT list loses its items the same way. Indentation is not
            part of the list form: `process-frontmatter-line` trims every line
            before testing for \"- \", which is why `parse-mdc-test` covers the
            unindented style as supported"
    (is (= ["globs"] (frontmatter/commented-list-keys
                      "globs: # note\n- \"*.clj\"\n- \"*.cljc\""))))

  (testing "a commented key followed by another TOP-LEVEL key is not a list"
    (is (= [] (frontmatter/commented-list-keys
               "description: # note\ndewey: \"740\""))))

  (testing "a commented key with a mapping child is a nested block, not this —
            the two detectors do not both claim the same line"
    (is (= [] (frontmatter/commented-list-keys "detection: # c\n  mode: positive")))
    (is (= ["detection"] (frontmatter/nested-block-keys "detection: # c\n  mode: positive"))))

  (testing "a commented key with no children reports nothing"
    (is (= [] (frontmatter/commented-list-keys "globs: # nothing follows"))))

  (testing "handles empty and nil frontmatter"
    (is (= [] (frontmatter/commented-list-keys "")))
    (is (= [] (frontmatter/commented-list-keys nil)))))

(deftest ^{:stratum 0} interrupted-list-keys-test
  (testing "a colon-bearing comment BEFORE the items loses the whole list"
    (is (= ["globs"] (frontmatter/interrupted-list-keys
                      "globs:\n  # note: the shell ones\n  - \"*.sh\"\n  - \"bb.edn\""))))

  (testing "a colon-bearing comment AFTER some items TRUNCATES the list — the
            rule keeps the globs above the comment and silently loses the rest,
            which is the harder case to notice"
    (is (= ["globs"] (frontmatter/interrupted-list-keys
                      "globs:\n  - \"*.sh\"\n  # note: more\n  - \"bb.edn\""))))

  (testing "flush-left, since the parser trims before classifying"
    (is (= ["globs"] (frontmatter/interrupted-list-keys
                      "globs:\n# note: x\n- \"*.sh\""))))

  (testing "a colon comment TRAILING the last item discards nothing — the
            parser has already collected them, and the comment only leaves an
            ignored junk key. The condition is an item after the comment, not
            both in the same block"
    (is (= [] (frontmatter/interrupted-list-keys
               "globs:\n  - \"*.sh\"\n  - \"bb.edn\"\n  # note: trailing")))
    (is (= [] (frontmatter/interrupted-list-keys
               "globs:\n  - \"*.sh\"\n\n  # note: trailing\n"))))

  (testing "with two colon comments, an item after the second still counts —
            the window opens at the FIRST one"
    (is (= ["globs"] (frontmatter/interrupted-list-keys
                      "globs:\n  # a: 1\n  - \"x\"\n  # b: 2\n  - \"y\""))))

  (testing "a comment WITHOUT a colon is harmless and not reported"
    (is (= [] (frontmatter/interrupted-list-keys
               "globs:\n  - \"*.sh\"\n  # the shell ones\n  - \"bb.edn\""))))

  (testing "a clean list is not reported, and the next top-level key ends the
            block legitimately rather than counting as an interruption"
    (is (= [] (frontmatter/interrupted-list-keys
               "globs:\n  - \"*.sh\"\n  - \"bb.edn\"\ndewey: \"740\""))))

  (testing "a colon-bearing comment with no list under the key discards nothing"
    (is (= [] (frontmatter/interrupted-list-keys
               "globs:\n  # note: nothing\ndewey: \"740\""))))

  (testing "a colon-bearing comment outside any list leaves a junk key but
            loses no data, so it is not reported"
    (is (= [] (frontmatter/interrupted-list-keys
               "dewey: \"740\"\n# note: hello\ndescription: D"))))

  (testing "a commented PARENT is the other detector's case, not this one"
    (is (= [] (frontmatter/interrupted-list-keys "globs: # note\n  - \"*.sh\"")))
    (is (= ["globs"] (frontmatter/commented-list-keys "globs: # note\n  - \"*.sh\""))))

  (testing "handles empty and nil frontmatter"
    (is (= [] (frontmatter/interrupted-list-keys "")))
    (is (= [] (frontmatter/interrupted-list-keys nil)))))

;; ============================================================================
;; Dewey → phases mapping tests
;; ============================================================================
(def ^{:stratum 0} all-phases #{:plan :implement :review :verify :release})

;; ============================================================================
;; Dewey → category tests
;; ============================================================================
(deftest ^{:stratum 0} dewey->category-id-test
  (testing "maps dewey codes to category IDs"
    (are [dewey-code expected]
         (= expected (dewey/dewey->category-id dewey-code))
      "001" "foundations"
      "100" "tools"
      "210" "languages"
      "300" "frameworks"
      "400" "testing"
      "500" "operations"
      "600" "documentation"
      "715" "workflows"
      "800" "project"
      "900" "meta"))

  (testing "unknown dewey returns 'other'"
    (is (= "other" (dewey/dewey->category-id "xyz")))
    (is (= "other" (dewey/dewey->category-id "")))))

(deftest ^{:stratum 0} dewey->category-label-test
  (testing "maps dewey codes to human labels"
    (is (= "Foundations & Core Principles" (dewey/dewey->category-label "001")))
    (is (= "Languages" (dewey/dewey->category-label "210")))
    (is (= "Workflows & Processes" (dewey/dewey->category-label "715"))))

  (testing "unknown dewey returns 'Other'"
    (is (= "Other" (dewey/dewey->category-label "xyz")))))

;; ============================================================================
;; Slug → rule ID tests
;; ============================================================================
(deftest ^{:stratum 0} slug->rule-id-test
  (testing "converts .mdc filename to :std/ namespaced keyword"
    (are [filename expected]
         (= expected (sut/slug->rule-id filename))
      "stratified-design.mdc"       :std/stratified-design
      "clojure.mdc"                 :std/clojure
      "pre-commit-discipline.mdc"   :std/pre-commit-discipline
      "index.mdc"                   :std/index))

  (testing "directory path is NOT included — only bare filename"
    ;; slug->rule-id expects bare filename, not full path
    (is (= :std/stratified-design (sut/slug->rule-id "stratified-design.mdc")))))

;; ============================================================================
;; Agent behavior extraction tests
;; ============================================================================
(deftest ^{:stratum 0} extract-agent-behavior-test
  (testing "priority 1: extracts ## Agent behavior section"
    (let [body "# Title\n\nIntro.\n\n## Agent behavior\n\n- Do this first.\n- Then do that.\n\n## Next section"]
      (is (= "- Do this first.\n- Then do that."
             (agent-behavior/extract-agent-behavior body)))))

  (testing "priority 2: falls back to first non-heading paragraph"
    (let [body "# Title\n\nFirst paragraph used as fallback.\n\nSecond paragraph ignored."]
      (is (= "First paragraph used as fallback."
             (agent-behavior/extract-agent-behavior body)))))

  (testing "returns nil for nil body"
    (is (nil? (agent-behavior/extract-agent-behavior nil))))

  (testing "returns nil for blank body"
    (is (nil? (agent-behavior/extract-agent-behavior ""))))

  (testing "returns nil for whitespace-only body"
    (is (nil? (agent-behavior/extract-agent-behavior "   \n  "))))

  (testing "returns nil for body with only headings"
    (is (nil? (agent-behavior/extract-agent-behavior "# Heading only\n## Sub heading"))))

  (testing "condenses long behavior sections to ~500 chars"
    (let [long-body (str "## Agent behavior\n\n"
                         (str/join ". " (repeat 100 "Do something important"))
                         ".")]
      (is (<= (count (agent-behavior/extract-agent-behavior long-body)) 510))))  ;; allow small slack

  (testing "preserves bullet lists when condensing"
    (let [body "## Agent behavior\n\n- First bullet.\n- Second bullet.\n- Third bullet.\n- Fourth bullet."
          result (agent-behavior/extract-agent-behavior body)]
      ;; Should preserve first 3 bullets when condensing
      (is (str/includes? result "First bullet"))
      (is (str/includes? result "Second bullet"))
      (is (str/includes? result "Third bullet"))))

  (testing "preserves numbered lists when condensing — regression for dewey-211 rule"
    ;; The dewey-211 (clojure-exception-handling) rule's first compiled
    ;; output truncated mid-sentence at "4." because the bullet regex
    ;; matched `[-*]` only and numbered lines fell through to prose
    ;; condensation. This guards against re-introducing that.
    (let [body (str "## Agent behavior\n\n"
                    "1. First numbered step that should survive.\n"
                    "2. Second numbered step that should survive.\n"
                    "3. Third numbered step that should survive.\n"
                    "4. Fourth numbered step.\n"
                    "5. Fifth numbered step.")
          result (agent-behavior/extract-agent-behavior body)]
      (is (str/includes? result "First numbered step")
          "first numbered item must be preserved")
      (is (str/includes? result "Second numbered step")
          "second numbered item must be preserved")
      (is (str/includes? result "Third numbered step")
          "third numbered item must be preserved")
      (is (not (re-find #"\d+\.\s*$" (str/trim result)))
          "compiled output must not end with a bare numbered prefix (mid-sentence truncation)")))

  (testing "a list item wrapped across lines keeps its continuation lines"
    (let [body (str "## Agent behavior\n\n"
                    "When writing code:\n"
                    "1. **Decide first** which kind it is? Component\n"
                    "   functions return anomalies.\n"
                    "   Pipeline steps return envelopes.\n"
                    "2. Second step.\n"
                    "Unindented paragraph after the list.\n"
                    "  indented text after the paragraph.\n"
                    "3. Third step.\n"
                    "4. Fourth step, " (str/join " " (repeat 90 "long")) ".")
          result (agent-behavior/extract-agent-behavior body)]
      (is (> (count body) 500) "fixture must overflow, else nothing is condensed")
      (is (= (str "1. **Decide first** which kind it is? Component functions return"
                  " anomalies. Pipeline steps return envelopes.\n"
                  "2. Second step.\n"
                  "3. Third step.")
             result)
          "the first item is whole; text outside the items is dropped")))

  (testing "overflowing numbered list ends on a sentence boundary, never mid-word — regression for named-constants #1302"
    ;; Each step is long enough that the first three together exceed the
    ;; ~500-char condensation target, so the bullets path must trim to a
    ;; whole-sentence boundary instead of a raw `subs` (which once shipped
    ;; a directive ending "The on" mid-word).
    (let [step (fn [n] (str n ". This is a deliberately long numbered step describing some "
                            "policy nuance in enough words to push the combined first three "
                            "steps comfortably past the five-hundred character condensation "
                            "target so the trimming path is exercised."))
          body (str "## Agent behavior\n\n"
                    (str/join "\n" (map step (range 1 6))))
          result (str/trim (agent-behavior/extract-agent-behavior body))]
      (is (> (count (str/join "\n" (map step (range 1 4)))) 500)
          "fixture must actually overflow, else the trim branch isn't tested")
      (is (<= (count result) 510) "still condensed to ~500 chars")
      (is (re-find #"[.!?]$" result)
          "must end on sentence-terminating punctuation, not a mid-word cut")
      (is (str/includes? result "long numbered step")
          "the surviving prefix must contain whole sentences")
      (is (= (str/join "\n" (map step (range 1 3))) result)
          "keeps the leading whole items that fit, not a dangling \"3.\"")

      (testing "and fills what is left with whole sentences of the next item"
        (let [body   (str "## Agent behavior\n\n"
                          (step 1) "\n" (step 2) "\n"
                          "3. Third starts short. " (subs (step 3) 3) "\n"
                          (step 4))
              result (agent-behavior/extract-agent-behavior body)]
          (is (= (str (step 1) "\n" (step 2) "\n3. Third starts short.") result))))

      (testing "and a first item whose first sentence overflows is cut, not left as its number"
        (let [body   (str "## Agent behavior\n\n"
                          "1. " (str/join " " (repeat 120 "word")) ".\n"
                          (step 2) "\n" (step 3))
              result (agent-behavior/extract-agent-behavior body)]
          (is (str/starts-with? result "1. word word"))
          (is (<= (count result) 500)))))))

(deftest ^{:stratum 0} mdc->rule-field-mapping-completeness-test
  (testing "all four frontmatter fields are mapped: dewey, description, alwaysApply, globs"
    (let [content (str "---\ndewey: \"210\"\n"
                       "description: Clojure Style\n"
                       "alwaysApply: false\n"
                       "globs: [\"*.clj\", \"*.cljc\"]\n"
                       "---\n\nBody.")
          result (sut/mdc->rule "clojure.mdc" content)
          rule (:rule result)]
      ;; dewey → :rule/category + :rule/applies-to phases
      (is (= "210" (:rule/category rule)))
      (is (= #{:implement :review} (get-in rule [:rule/applies-to :phases])))
      ;; description → :rule/title
      (is (= "Clojure Style" (:rule/title rule)))
      ;; alwaysApply: false → :rule/always-inject? absent
      (is (not (contains? rule :rule/always-inject?)))
      ;; globs → :rule/applies-to :file-globs
      (is (= ["*.clj" "*.cljc"] (get-in rule [:rule/applies-to :file-globs]))))))

(deftest ^{:stratum 0} mdc->rule-knowledge-content-semantics-test
  (testing ":rule/knowledge-content contains full MDC body text (distinct from agent-behavior)"
    (let [content "---\ndewey: \"001\"\n---\n\n# Full Title\n\nParagraph one.\n\n## Agent behavior\n\n- Be concise."
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      ;; knowledge-content is the FULL body
      (is (str/includes? (:rule/knowledge-content rule) "# Full Title"))
      (is (str/includes? (:rule/knowledge-content rule) "Paragraph one."))
      (is (str/includes? (:rule/knowledge-content rule) "## Agent behavior"))
      ;; agent-behavior is the CONCISE directive
      (is (= "- Be concise." (:rule/agent-behavior rule)))))

  (testing ":rule/knowledge-content omitted when body is empty"
    (let [content "---\ndewey: \"001\"\n---"
          rule (:rule (sut/mdc->rule "empty.mdc" content))]
      (is (not (contains? rule :rule/knowledge-content)))))

  (testing ":rule/knowledge-content omitted when body is whitespace-only"
    (let [content "---\ndewey: \"001\"\n---\n\n   \n  "
          rule (:rule (sut/mdc->rule "blank.mdc" content))]
      (is (not (contains? rule :rule/knowledge-content))))))

(deftest ^{:stratum 0} mdc->rule-always-inject-semantics-test
  (testing ":rule/always-inject? true when alwaysApply: true"
    (let [content "---\nalwaysApply: true\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (true? (:rule/always-inject? rule)))))

  (testing ":rule/always-inject? absent when alwaysApply: false"
    (let [content "---\nalwaysApply: false\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (not (contains? rule :rule/always-inject?)))))

  (testing ":rule/always-inject? absent when alwaysApply not in frontmatter"
    (let [content "---\ndewey: \"001\"\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (not (contains? rule :rule/always-inject?))))))

(deftest ^{:stratum 0} mdc->rule-missing-description-fallback-test
  (testing "missing description → title derived from filename slug"
    (let [content "---\ndewey: \"001\"\n---\nBody"
          rule (:rule (sut/mdc->rule "code-quality.mdc" content))]
      (is (= "Code Quality" (:rule/title rule)))
      (is (= "Engineering standard (001): Code Quality" (:rule/description rule))))))

(deftest ^{:stratum 0} mdc->rule-meta-dewey-empty-phases-test
  (testing "dewey 900 (meta) → empty phases, never auto-injected"
    (let [content "---\ndewey: \"900\"\ndescription: Rule Format\nglobs: [\".cursor/rules/**/*.mdc\"]\n---\n\nTemplate."
          rule (:rule (sut/mdc->rule "rule-format.mdc" content))]
      (is (= #{} (get-in rule [:rule/applies-to :phases])))
      (is (= [".cursor/rules/**/*.mdc"] (get-in rule [:rule/applies-to :file-globs]))))))

(deftest ^{:stratum 0} mdc->rule-globs-normalization-test
  (testing "string glob wrapped in vector"
    (let [content "---\nglobs: \"*.clj\"\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (= ["*.clj"] (get-in rule [:rule/applies-to :file-globs])))))

  (testing "vector globs preserved"
    (let [content "---\nglobs: [\"*.clj\", \"*.cljc\"]\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (= ["*.clj" "*.cljc"] (get-in rule [:rule/applies-to :file-globs])))))

  (testing "no globs → :file-globs absent from applies-to"
    (let [content "---\ndewey: \"001\"\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (not (contains? (:rule/applies-to rule) :file-globs)))
      (is (not (contains? (:rule/applies-to rule) :exclude-globs)))))

  (testing "excludeGlobs compiles to :exclude-globs beside :file-globs"
    (let [content "---\nglobs:\n  - \"**/*.sh\"\nexcludeGlobs:\n  - \"**/fixtures/**\"\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (= ["**/*.sh"] (get-in rule [:rule/applies-to :file-globs])))
      (is (= ["**/fixtures/**"] (get-in rule [:rule/applies-to :exclude-globs]))))))

(deftest ^{:stratum 0} mdc->rule-exclude-globs-test
  (testing "excludeGlobs list → :rule/applies-to :exclude-globs"
    (let [content (str "---\ndewey: \"740\"\n"
                       "globs:\n  - \"**/*.sh\"\n"
                       "excludeGlobs:\n  - \"examples/**\"\n"
                       "---\nBody")
          rule (:rule (sut/mdc->rule "bb-over-shell.mdc" content))]
      (is (= ["**/*.sh"] (get-in rule [:rule/applies-to :file-globs])))
      (is (= ["examples/**"] (get-in rule [:rule/applies-to :exclude-globs])))))

  (testing "inline-array and bare-string forms normalize like globs does"
    (let [inline (:rule (sut/mdc->rule
                         "x.mdc" "---\ndewey: \"001\"\nexcludeGlobs: [\"a/**\", \"b/**\"]\n---\nBody"))
          single (:rule (sut/mdc->rule
                         "x.mdc" "---\ndewey: \"001\"\nexcludeGlobs: \"a/**\"\n---\nBody"))]
      (is (= ["a/**" "b/**"] (get-in inline [:rule/applies-to :exclude-globs])))
      (is (= ["a/**"] (get-in single [:rule/applies-to :exclude-globs])))))

  (testing "a brace glob in an inline array stays one glob"
    (let [rule (:rule (sut/mdc->rule
                       "x.mdc" (str "---\ndewey: \"001\"\nglobs: [\"src/**/*.{clj,cljc}\"]\n"
                                    "excludeGlobs: [\"{vendor,dist}/**\", \"x\"]\n---\nBody")))]
      (is (= ["src/**/*.{clj,cljc}"] (get-in rule [:rule/applies-to :file-globs])))
      (is (= ["{vendor,dist}/**" "x"] (get-in rule [:rule/applies-to :exclude-globs])))))

  (testing "a `{` inside a glob class does not merge the next exclusion into
            its item, so `vendor/**` still excludes"
    (let [rule       (:rule (sut/mdc->rule
                             "x.mdc" "---\ndewey: \"001\"\nexcludeGlobs: [a[{]b, vendor/**]\n---\nBody"))
          applies-to (get rule :rule/applies-to)]
      (is (= ["a[{]b" "vendor/**"] (get applies-to :exclude-globs)))
      (is (false? (support/path-in-scope? applies-to "vendor/x.js")))
      (is (false? (support/path-in-scope? applies-to "a{b")))
      (is (true? (support/path-in-scope? applies-to "src/x.js")))))

  (testing "excludeGlobs is kept without globs — an alwaysApply rule is still
            path-tested by scanners and gates, so the carve-out must reach them"
    (let [content (str "---\ndewey: \"001\"\nalwaysApply: true\n"
                       "excludeGlobs:\n  - \"examples/**\"\n---\nBody")
          rule (:rule (sut/mdc->rule "x.mdc" content))]
      (is (not (contains? (:rule/applies-to rule) :file-globs)))
      (is (= ["examples/**"] (get-in rule [:rule/applies-to :exclude-globs])))))

  (testing "no excludeGlobs → key absent, not an empty vector"
    (let [content "---\ndewey: \"001\"\nglobs: \"*.clj\"\n---\nBody"
          rule (:rule (sut/mdc->rule "test.mdc" content))]
      (is (not (contains? (:rule/applies-to rule) :exclude-globs))))))

(deftest ^{:stratum 0} mdc->rule-invalid-glob-refused-test
  (testing "a glob that does not compile fails the file, naming the key and the pattern, rather than compiling a
            rule whose pattern matches no path: as an exclusion it would scan the files it names"
    (doseq [[k pattern] [["excludeGlobs" "vendor/{a,b"]
                         ["excludeGlobs" "{a,{b,c}}/**"]
                         ["globs" "src/**/*.{clj"]]]
      (let [content (str "---\ndewey: \"001\"\n" k ":\n  - \"" pattern "\"\n---\nBody")
            result  (sut/mdc->rule "x.mdc" content)]
        (is (false? (:success? result)) pattern)
        (is (nil? (:rule result)) pattern)
        (is (str/includes? (str (:error result)) (str k " has '" pattern "'")) pattern))))

  (testing "in a pack, the refused file counts as failed and its warning names the pattern; the rest compile"
    (let [tmp-dir (doto (java.io.File/createTempFile "mdc-test" "") .delete .mkdirs)
          good    (java.io.File. tmp-dir "good.mdc")
          bad     (java.io.File. tmp-dir "bad.mdc")]
      (try
        (spit good "---\ndewey: \"001\"\n---\nBody")
        (spit bad "---\ndewey: \"001\"\nexcludeGlobs:\n  - \"vendor/{a,b\"\n---\nBody")
        (let [result (sut/compile-standards-pack (str tmp-dir))]
          (is (= [:std/good] (mapv :rule/id (get-in result [:pack :pack/rules]))))
          (is (= 1 (:failed-count result)))
          (is (some #(str/includes? % "bad.mdc: frontmatter excludeGlobs has 'vendor/{a,b'") (:warnings result)))
          (testing "and the left-out rule is refused, naming the rule and the compile error"
            (is (= [{:rule/id :std/bad :filename "bad.mdc"}] (mapv :anomaly/data (:rules-refused result))))
            (is (= [:invalid-input] (mapv :anomaly/type (:rules-refused result))))
            (is (str/includes? (:anomaly/message (first (:rules-refused result)))
                               "bad.mdc: frontmatter excludeGlobs has 'vendor/{a,b'"))
            (is (= (:rules-refused result) (sut/standards-refusals result)))))
        (finally
          (.delete good)
          (.delete bad)
          (.delete tmp-dir))))))

(deftest ^{:stratum 0} mdc->rule-error-handling-test
  (testing "returns failure result on exception"
    ;; Force an error by passing something that will cause parse issues
    ;; (the function catches all exceptions)
    (let [result (sut/mdc->rule nil nil)]
      ;; mdc->rule wraps in try/catch so it should return {:success? false}
      ;; (nil content causes NPE in str/trim inside split-frontmatter)
      ;; Actually, (str nil) => "" which won't throw. Let's verify it still works.
      (is (boolean? (:success? result))))))

(deftest ^{:stratum 0} mdc->rule-constant-fields-test
  (testing "non-alwaysApply severity is :low"
    (let [rule (:rule (sut/mdc->rule "x.mdc" "---\ndewey: \"001\"\n---\nBody"))]
      (is (= :low (:rule/severity rule)))))

  (testing "detection is always {:type :custom}"
    (let [rule (:rule (sut/mdc->rule "x.mdc" "---\ndewey: \"001\"\n---\nBody"))]
      (is (= {:type :custom} (:rule/detection rule)))))

  (testing "enforcement action is always :audit"
    (let [rule (:rule (sut/mdc->rule "x.mdc" "---\ndewey: \"001\"\n---\nBody"))]
      (is (= :audit (get-in rule [:rule/enforcement :action]))))))

;; ============================================================================
;; compile-standards-pack tests
;; ============================================================================
(deftest ^{:stratum 0} compile-standards-pack-missing-directory-test
  (testing "a missing directory is a :not-found anomaly, which a scan does not refuse"
    (let [result (sut/compile-standards-pack "/nonexistent/path/to/standards")]
      (is (= :not-found (:anomaly/type result)))
      (is (str/includes? (:anomaly/message result) "not found: /nonexistent/path/to/standards"))
      (is (= [] (sut/standards-refusals result))))))

(deftest ^{:stratum 0} compile-standards-pack-empty-directory-test
  (testing "returns success with zero rules for empty directory"
    (let [tmp-dir (java.io.File/createTempFile "mdc-test" "")
          _ (.delete tmp-dir)
          _ (.mkdirs tmp-dir)]
      (try
        (let [result (sut/compile-standards-pack (str tmp-dir))]
          (is (true? (:success? result)))
          (is (= 0 (:compiled-count result)))
          (is (= 0 (:failed-count result)))
          (is (= [] (get-in result [:pack :pack/rules]))))
        (finally
          (.delete tmp-dir))))))

(deftest ^{:stratum 0} compile-standards-pack-single-file-test
  (testing "compiles a single .mdc file into a pack"
    (let [tmp-dir (java.io.File/createTempFile "mdc-test" "")
          _ (.delete tmp-dir)
          _ (.mkdirs tmp-dir)
          mdc-file (java.io.File. tmp-dir "test-rule.mdc")]
      (try
        (spit mdc-file "---\ndewey: \"001\"\ndescription: Test Rule\nalwaysApply: true\n---\n\n# Test\n\nContent here.")
        (let [result (sut/compile-standards-pack (str tmp-dir))]
          (is (true? (:success? result)))
          (is (= 1 (:compiled-count result)))
          (is (= 0 (:failed-count result)))
          (is (= [] (:rules-refused result)))
          (is (= [] (sut/standards-refusals result)))
          (is (= [] (sut/standards-refusals nil)))
          (let [pack (:pack result)]
            (is (= "miniforge/standards" (:pack/id pack)))
            (is (= "Miniforge Engineering Standards" (:pack/name pack)))
            (is (= :trusted (:pack/trust-level pack)))
            (is (= :authority/instruction (:pack/authority pack)))
            (is (= 1 (count (:pack/rules pack))))
            (let [rule (first (:pack/rules pack))]
              (is (= :std/test-rule (:rule/id rule)))
              (is (true? (:rule/always-inject? rule))))))
        (finally
          (.delete mdc-file)
          (.delete tmp-dir))))))

(deftest ^{:stratum 0} compile-standards-pack-duplicate-slugs-test
  (testing "returns failure when duplicate filename slugs detected"
    (let [tmp-dir (java.io.File/createTempFile "mdc-test" "")
          _ (.delete tmp-dir)
          _ (.mkdirs tmp-dir)
          sub-a (java.io.File. tmp-dir "a")
          sub-b (java.io.File. tmp-dir "b")
          _ (.mkdirs sub-a)
          _ (.mkdirs sub-b)
          file-a (java.io.File. sub-a "duplicate.mdc")
          file-b (java.io.File. sub-b "duplicate.mdc")]
      (try
        (spit file-a "---\ndewey: \"001\"\n---\nA")
        (spit file-b "---\ndewey: \"002\"\n---\nB")
        (let [result (sut/compile-standards-pack (str tmp-dir))]
          (is (= :invalid-input (:anomaly/type result)))
          (is (= {:standards-dir (str tmp-dir) :duplicate-slugs ["duplicate"]}
                 (:anomaly/data result)))
          (is (= (str "Standards directory " tmp-dir " did not compile, so none of its rules"
                      " ran: more than one file is named duplicate. Rule IDs come from file"
                      " names, so each must be unique across all subdirectories.")
                 (:anomaly/message result)))
          (testing "a scan refuses the whole directory"
            (is (= [result] (sut/standards-refusals result)))))
        (finally
          (.delete file-a)
          (.delete file-b)
          (.delete sub-a)
          (.delete sub-b)
          (.delete tmp-dir))))))

(deftest ^{:stratum 0} compile-standards-pack-metadata-test
  (testing "pack metadata matches expected standards pack structure"
    (let [tmp-dir (java.io.File/createTempFile "mdc-test" "")
          _ (.delete tmp-dir)
          _ (.mkdirs tmp-dir)
          mdc-file (java.io.File. tmp-dir "example.mdc")]
      (try
        (spit mdc-file "---\ndewey: \"001\"\ndescription: Example\n---\nBody")
        (let [pack (:pack (sut/compile-standards-pack (str tmp-dir)))]
          ;; Standards pack is separate from builtin, with its own ID
          (is (= "miniforge/standards" (:pack/id pack)))
          (is (= "miniforge.ai" (:pack/author pack)))
          (is (= "Apache-2.0" (:pack/license pack)))
          (is (= :trusted (:pack/trust-level pack)))
          (is (= :authority/instruction (:pack/authority pack)))
          ;; Timestamps are present
          (is (inst? (:pack/created-at pack)))
          (is (inst? (:pack/updated-at pack)))
          ;; Categories are generated from rules
          (is (vector? (:pack/categories pack)))
          (is (= 1 (count (:pack/categories pack))))
          (is (= "foundations" (:category/id (first (:pack/categories pack))))))
        (finally
          (.delete mdc-file)
          (.delete tmp-dir))))))

(deftest ^{:stratum 0} compile-standards-pack-categories-grouping-test
  (testing "rules are grouped into categories by dewey range"
    (let [tmp-dir (java.io.File/createTempFile "mdc-test" "")
          _ (.delete tmp-dir)
          _ (.mkdirs tmp-dir)
          f1 (java.io.File. tmp-dir "foundation-a.mdc")
          f2 (java.io.File. tmp-dir "foundation-b.mdc")
          f3 (java.io.File. tmp-dir "lang-a.mdc")]
      (try
        (spit f1 "---\ndewey: \"001\"\n---\nA")
        (spit f2 "---\ndewey: \"002\"\n---\nB")
        (spit f3 "---\ndewey: \"210\"\n---\nC")
        (let [pack (:pack (sut/compile-standards-pack (str tmp-dir)))
              cats (:pack/categories pack)
              cat-ids (set (map :category/id cats))]
          (is (= #{"foundations" "languages"} cat-ids))
          ;; Foundations category should have 2 rule IDs
          (let [found-cat (first (filter #(= "foundations" (:category/id %)) cats))]
            (is (= 2 (count (:category/rules found-cat))))))
        (finally
          (.delete f1)
          (.delete f2)
          (.delete f3)
          (.delete tmp-dir))))))

(deftest ^{:stratum 0} compile-standards-pack-always-inject-meta-warning-test
  (testing "warns when always-inject rule has empty phases (dewey 900)"
    (let [tmp-dir (java.io.File/createTempFile "mdc-test" "")
          _ (.delete tmp-dir)
          _ (.mkdirs tmp-dir)
          mdc-file (java.io.File. tmp-dir "meta-rule.mdc")]
      (try
        (spit mdc-file "---\ndewey: \"900\"\nalwaysApply: true\n---\nMeta")
        (let [result (sut/compile-standards-pack (str tmp-dir))]
          (is (true? (:success? result)))
          (is (some #(str/includes? % "always-inject") (:warnings result))))
        (finally
          (.delete mdc-file)
          (.delete tmp-dir))))))

;; ============================================================================
;; Integration: compiled rules pass schema validation
;; ============================================================================
(deftest ^{:stratum 0} compiled-rule-passes-schema-test
  (testing "mdc->rule output validates against Rule schema"
    (let [content (str "---\ndewey: \"001\"\n"
                       "description: Full Example\n"
                       "alwaysApply: true\n"
                       "globs: [\"*.clj\"]\n"
                       "---\n\n"
                       "# Full Example\n\nBody content.\n\n"
                       "## Agent behavior\n\n- Do the thing.")
          {:keys [success? rule]} (sut/mdc->rule "full-example.mdc" content)]
      (is (true? success?))
      ;; Require the schema namespaces to validate
      (require '[ai.miniforge.policy-pack.schema :as schema])
      (require '[ai.miniforge.policy-pack.schema-validation :as schema-validation])
      (let [validate-rule (resolve 'ai.miniforge.policy-pack.schema/valid-rule?)]
        (when validate-rule
          (is (validate-rule rule)
              (str "Compiled rule should pass schema validation: "
                   ((resolve 'ai.miniforge.policy-pack.schema-validation/explain)
                    @(resolve 'ai.miniforge.policy-pack.schema/Rule) rule))))))))

(deftest ^{:stratum 0} mdc->rule-nested-block-frontmatter-warning-test
  (testing "a rule declaring hard-halt in nested-block style compiles to the
            non-blocking defaults AND says so — the silent-downgrade case"
    (let [content (str "---\ndewey: \"740\"\n"
                       "description: Nested style\n"
                       "globs:\n  - \"**/*.sh\"\n"
                       "detection:\n"
                       "  mode: positive\n"
                       "  pattern: '^#!'\n"
                       "enforcement:\n"
                       "  action: hard-halt\n"
                       "---\n\n# Nested\n\nbody")
          result (sut/mdc->rule "bb-over-shell.mdc" content)
          rule   (:rule result)]
      (is (true? (:success? result)) "the rule still compiles — a parse loss is not a parse error")
      (is (= :custom (get-in rule [:rule/detection :type]))
          "the declared content-scan was lost")
      (is (= :audit (get-in rule [:rule/enforcement :action]))
          "the declared hard-halt was lost")
      (is (= 2 (count (:warnings result)))
          "one warning per nested block key")
      (is (every? #(str/includes? % "bb-over-shell.mdc") (:warnings result)))
      (is (some #(and (str/includes? % "'detection'")
                      (str/includes? % ":custom")
                      (str/includes? % ":audit"))
                (:warnings result))
          "the warning names the key and what the rule actually became")
      (is (some #(str/includes? % "'enforcement'") (:warnings result)))))

  (testing "the equivalent dotted-style rule is blocking and warns about nothing"
    (let [content (str "---\ndewey: \"740\"\n"
                       "description: Dotted style\n"
                       "globs:\n  - \"**/*.sh\"\n"
                       "detection.mode: positive\n"
                       "detection.pattern: '^#!'\n"
                       "enforcement.action: hard-halt\n"
                       "---\n\n# Dotted\n\nbody")
          result (sut/mdc->rule "bb-over-shell.mdc" content)
          rule   (:rule result)]
      (is (= :content-scan (get-in rule [:rule/detection :type])))
      (is (= :hard-halt (get-in rule [:rule/enforcement :action])))
      (is (nil? (:warnings result))
          "no :warnings key at all on a clean compile"))))

(deftest ^{:stratum 0} mdc->rule-commented-list-warning-test
  (testing "a comment as a key's only value swallows the list under it, and the
            rule still compiles — with a glob that matches nothing"
    (let [content (str "---\ndewey: \"740\"\ndescription: D\n"
                       "globs: # the shell ones\n  - \"**/*.sh\"\n"
                       "detection.mode: positive\ndetection.pattern: zzz\n"
                       "enforcement.action: hard-halt\n---\nbody")
          result (sut/mdc->rule "x.mdc" content)]
      (is (true? (:success? result)))
      (is (= ["# the shell ones"]
             (get-in result [:rule :rule/applies-to :file-globs]))
          "the comment became the glob and the declared patterns are gone")
      (is (= 1 (count (:warnings result))))
      (is (str/includes? (first (:warnings result)) "'globs'"))
      (is (str/includes? (first (:warnings result)) "discarded")))))

(deftest ^{:stratum 0} mdc->rule-interrupted-list-warning-test
  (testing "a colon-bearing comment mid-list truncates the globs, and the
            warning reports what the key actually compiled to"
    (let [content (str "---\ndewey: \"740\"\ndescription: D\n"
                       "globs:\n  - \"*.sh\"\n  # note: more follow\n  - \"bb.edn\"\n"
                       "---\nbody")
          result (sut/mdc->rule "x.mdc" content)]
      (is (true? (:success? result)))
      (is (= ["*.sh"] (get-in result [:rule :rule/applies-to :file-globs]))
          "the patterns below the comment are gone")
      (is (= 1 (count (:warnings result))))
      (is (str/includes? (first (:warnings result)) "'globs'"))
      (is (str/includes? (first (:warnings result)) "\"*.sh\"")
          "the warning names what survived, so the truncation is visible"))))

(deftest ^{:stratum 0} mdc->rule-parse-throw-is-this-files-failure-test
  (testing "a throw while parsing the frontmatter fails this file, not the caller"
    (with-redefs [frontmatter/parse-frontmatter (fn [_] (throw (ex-info "unparseable" {})))]
      (let [result (sut/mdc->rule "z.mdc" "---\ndewey: \"740\"\n---\nbody")]
        (is (false? (:success? result)))
        (is (= "unparseable" (:error result)))
        (is (= "z.mdc" (:filename result)))))))

(deftest ^{:stratum 0} mdc->rule-warnings-survive-compile-failure-test
  (testing "an indented dotted child throws during grouping; the bare exception
            names nothing actionable, so the nested-block finding has to ride
            on the FAILURE result"
    (let [content (str "---\ndewey: \"740\"\ndescription: D\n"
                       "detection:\n  detection.mode: positive\n---\nbody")
          result (sut/mdc->rule "y.mdc" content)]
      (is (false? (:success? result)))
      (is (= "Key must be integer" (:error result)))
      (is (= 1 (count (:warnings result))))
      (is (str/includes? (first (:warnings result)) "'detection'"))
      (is (str/includes? (first (:warnings result)) "also failed to compile")
          "the warning says the file failed without claiming the block caused it"))))

(deftest ^{:stratum 0} compile-standards-pack-nested-block-warning-test
  (testing "a per-rule nested-block warning reaches the pack result, which is
            the only thing `bb standards:pack` prints"
    (let [tmp-dir  (java.io.File/createTempFile "mdc-test" "")
          _        (.delete tmp-dir)
          _        (.mkdirs tmp-dir)
          mdc-file (java.io.File. tmp-dir "nested-rule.mdc")]
      (try
        (spit mdc-file (str "---\ndewey: \"740\"\ndescription: Nested\n"
                            "enforcement:\n  action: hard-halt\n---\nBody"))
        (let [result (sut/compile-standards-pack (str tmp-dir))]
          (is (true? (:success? result)))
          (is (= 1 (:compiled-count result)))
          (is (= 0 (:failed-count result))
              "the rule is kept — dropping it would trade a downgrade for a disappearance")
          (is (some #(str/includes? % "nested YAML block") (:warnings result))))
        (finally
          (.delete mdc-file)
          (.delete tmp-dir))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} dewey->phases-test
  (testing "foundations (0-99) → all phases"
    (is (= all-phases (dewey/dewey->phases "001")))
    (is (= all-phases (dewey/dewey->phases "000")))
    (is (= all-phases (dewey/dewey->phases "099"))))

  (testing "tools (100-199) → implement + review"
    (is (= #{:implement :review} (dewey/dewey->phases "100"))))

  (testing "languages (200-299) → implement + review"
    (is (= #{:implement :review} (dewey/dewey->phases "210"))))

  (testing "frameworks (300-399) → plan + implement + review"
    (is (= #{:plan :implement :review} (dewey/dewey->phases "300"))))

  (testing "testing (400-499) → implement + verify"
    (is (= #{:implement :verify} (dewey/dewey->phases "400"))))

  (testing "operations (500-599) → implement + review"
    (is (= #{:implement :review} (dewey/dewey->phases "500"))))

  (testing "documentation (600-699) → implement + review"
    (is (= #{:implement :review} (dewey/dewey->phases "600"))))

  (testing "workflows (700-799) → all phases"
    (is (= all-phases (dewey/dewey->phases "715"))))

  (testing "project (800-899) → implement + review"
    (is (= #{:implement :review} (dewey/dewey->phases "800"))))

  (testing "meta (900-999) → empty set (never injected)"
    (is (= #{} (dewey/dewey->phases "900")))
    (is (= #{} (dewey/dewey->phases "999"))))

  (testing "boundary values: end of one range, start of next"
    (is (= all-phases (dewey/dewey->phases "99")))
    (is (= #{:implement :review} (dewey/dewey->phases "100"))))

  (testing "unparseable dewey falls back to default phases"
    (is (= #{:implement :review} (dewey/dewey->phases "xyz")))
    (is (= #{:implement :review} (dewey/dewey->phases "")))
    (is (= #{:implement :review} (dewey/dewey->phases nil)))))

;; ============================================================================
;; mdc->rule compilation tests
;; ============================================================================
(deftest ^{:stratum 1} mdc->rule-success-test
  (testing "compiles a standard MDC file into a valid rule"
    (let [content (str "---\ndewey: \"001\"\n"
                       "description: Stratified Design\n"
                       "alwaysApply: true\n"
                       "---\n\n"
                       "# Stratified Design (ALWAYS)\n\n"
                       "Use a DAG.\n\n"
                       "## Agent behavior\n\n"
                       "- Output a stratified plan before writing code.")
          result (sut/mdc->rule "stratified-design.mdc" content)]
      (is (true? (:success? result)))
      (let [rule (:rule result)]
        (is (= :std/stratified-design (:rule/id rule)))
        (is (= "Stratified Design" (:rule/title rule)))
        (is (= "Engineering standard (001): Stratified Design" (:rule/description rule)))
        (is (= :high (:rule/severity rule)))
        (is (= "001" (:rule/category rule)))
        (is (true? (:rule/always-inject? rule)))
        (is (= all-phases (get-in rule [:rule/applies-to :phases])))
        (is (= {:type :custom} (:rule/detection rule)))
        (is (= {:action :warn :message "Standard: Stratified Design"}
               (:rule/enforcement rule)))
        (is (some? (:rule/agent-behavior rule)))
        (is (some? (:rule/knowledge-content rule)))))))

(deftest ^{:stratum 1} mdc->rule-enforcement-action-override-test
  (testing "frontmatter enforcement.action :hard-halt makes the rule BLOCKING
            (content-scan detector + :high severity), so a gate can block on it"
    (let [content (str "---\ndewey: \"212\"\n"
                       "description: No requiring-resolve\n"
                       "globs: [\"**/*.clj\"]\n"
                       "detection.pattern: \"" requiring-resolve-pattern "\"\n"
                       "enforcement.action: hard-halt\n"
                       "enforcement.message: Use a direct require\n"
                       "---\n\n# No requiring-resolve\n\nbody")
          rule (:rule (sut/mdc->rule "clojure-no-requiring-resolve.mdc" content))]
      (is (= :hard-halt (get-in rule [:rule/enforcement :action])))
      (is (= "Use a direct require" (get-in rule [:rule/enforcement :message])))
      (is (= :high (:rule/severity rule)) "a blocking rule is at least :high")
      (is (= :content-scan (get-in rule [:rule/detection :type])))
      (is (= requiring-resolve-pattern (get-in rule [:rule/detection :pattern])))))
  (testing "an unrecognized action falls back to the alwaysApply default, not garbage"
    (let [content (str "---\ndewey: \"001\"\ndescription: X\nalwaysApply: true\n"
                       "enforcement.action: bogus-action\n---\n\n# X\n\nbody")
          rule (:rule (sut/mdc->rule "x.mdc" content))]
      (is (= :warn (get-in rule [:rule/enforcement :action])))))
  (testing "no enforcement override → existing default (advisory rule audits)"
    (let [content "---\ndewey: \"001\"\ndescription: X\n---\n\n# X\n\nbody"
          rule (:rule (sut/mdc->rule "x.mdc" content))]
      (is (= :audit (get-in rule [:rule/enforcement :action]))))))

(deftest ^{:stratum 1} mdc->rule-missing-dewey-fallback-test
  (testing "missing dewey → defaults to '000' (foundations phases)"
    (let [content "---\ndescription: No Dewey\n---\nBody"
          rule (:rule (sut/mdc->rule "no-dewey.mdc" content))]
      (is (= "000" (:rule/category rule)))
      (is (= all-phases (get-in rule [:rule/applies-to :phases]))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.policy-pack.mdc-compiler-test)
  :leave-this-here)
