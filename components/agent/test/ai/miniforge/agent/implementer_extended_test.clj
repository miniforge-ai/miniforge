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
(ns ai.miniforge.agent.implementer-extended-test
  "Extended tests for implementer: response parsing, code block extraction,
   language detection, artifact repair edge cases, formatting, and prior-attempts."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.implementer :as impl]
   [ai.miniforge.agent.implementer.code :as impl-code]
   [ai.miniforge.agent.implementer.collect :as impl-collect]
   [ai.miniforge.agent.implementer.prompt :as impl-prompt]
   [ai.miniforge.agent.implementer.repair :as impl-repair]
   [ai.miniforge.agent.implementer.response :as impl-response]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

;; parse-code-response tests
(deftest ^{:stratum 0} parse-code-response-edn-block-test
  (testing "parses EDN from fenced clojure code block"
    (let [text "Here is the code:\n```clojure\n{:code/id #uuid \"550e8400-e29b-41d4-a716-446655440000\"\n :code/files [{:path \"src/core.clj\" :content \"(ns core)\" :action :create}]}\n```"
          result (impl-code/parse-code-response text)]
      (is (map? result))
      (is (vector? (:code/files result)))))

  (testing "parses EDN from fenced edn code block"
    (let [text "```edn\n{:code/id #uuid \"550e8400-e29b-41d4-a716-446655440000\"}\n```"
          result (impl-code/parse-code-response text)]
      (is (map? result))))

  (testing "parses EDN from unfenced code block"
    (let [text "```\n{:status :already-implemented :summary \"done\"}\n```"
          result (impl-code/parse-code-response text)]
      (is (map? result)))))

(deftest ^{:stratum 0} parse-code-response-raw-edn-test
  (testing "parses raw EDN map directly"
    (let [text "{:code/id #uuid \"550e8400-e29b-41d4-a716-446655440000\" :code/files []}"
          result (impl-code/parse-code-response text)]
      (is (map? result))
      (is (= [] (:code/files result)))))

  (testing "returns nil for raw EDN that is not a map"
    (is (nil? (impl-code/parse-code-response "[:vector :not :map]")))
    (is (nil? (impl-code/parse-code-response "42")))))

(deftest ^{:stratum 0} parse-code-response-inline-status-test
  (testing "parses inline already-implemented status"
    (let [text "The feature is already present. {:status :already-implemented :summary \"Already done\"}"
          result (impl-code/parse-code-response text)]
      (is (map? result))
      (is (= :already-implemented (:status result)))
      (is (= "Already done" (:summary result)))))

  (testing "does not accept bare :already-implemented keyword without map format"
    (let [text "The requested changes are already in place. :already-implemented"
          result (impl-code/parse-code-response text)]
      (is (nil? result))))

  (testing "does not accept prose-only :already-implemented claims"
    (let [text "After reviewing the codebase, I can see that this feature is :already-implemented in the current code."
          result (impl-code/parse-code-response text)]
      (is (nil? result)))))

(deftest ^{:stratum 0} parse-code-response-nil-cases-test
  (testing "returns nil for plain text without EDN"
    (is (nil? (impl-code/parse-code-response "Just some regular text without any EDN."))))

  (testing "returns nil for empty string"
    (is (nil? (impl-code/parse-code-response ""))))

  (testing "returns nil for nil input"
    (is (nil? (impl-code/parse-code-response nil))))

  (testing "returns nil for invalid EDN in code block"
    (is (nil? (impl-code/parse-code-response "```clojure\n{{{invalid\n```")))))

;; extract-code-blocks tests
(deftest ^{:stratum 0} extract-code-blocks-single-block-test
  (testing "extracts a single fenced code block"
    (let [text "### src/core.clj\n```clojure\n(ns core)\n```"
          result (impl-code/extract-code-blocks text)]
      (is (= 1 (count result)))
      (is (= "src/core.clj" (:path (first result))))
      (is (= "(ns core)" (:content (first result))))
      (is (= :create (:action (first result)))))))

(deftest ^{:stratum 0} extract-code-blocks-multiple-blocks-test
  (testing "extracts multiple code blocks with heading paths"
    (let [text (str "### src/a.clj\n```clojure\n(ns a)\n```\n\n"
                    "### src/b.clj\n```clojure\n(ns b)\n```")
          result (impl-code/extract-code-blocks text)]
      (is (= 2 (count result)))
      (is (= "src/a.clj" (:path (first result))))
      (is (= "src/b.clj" (:path (second result)))))))

(deftest ^{:stratum 0} extract-code-blocks-bold-path-test
  (testing "extracts path from bold markdown"
    (let [text "**src/util.clj**\n```clojure\n(ns util)\n```"
          result (impl-code/extract-code-blocks text)]
      (is (= 1 (count result)))
      (is (= "src/util.clj" (:path (first result)))))))

(deftest ^{:stratum 0} extract-code-blocks-file-label-test
  (testing "extracts path from 'File:' label"
    (let [text "File: src/handler.clj\n```clojure\n(ns handler)\n```"
          result (impl-code/extract-code-blocks text)]
      (is (= 1 (count result)))
      (is (= "src/handler.clj" (:path (first result)))))))

(deftest ^{:stratum 0} extract-code-blocks-no-blocks-test
  (testing "returns nil when no code blocks found"
    (is (nil? (impl-code/extract-code-blocks "Just plain text, no code blocks.")))
    (is (nil? (impl-code/extract-code-blocks "")))))

(deftest ^{:stratum 0} extract-code-blocks-pathless-block-test
  (testing "rejects pathless fenced code blocks"
    (let [text "Here's some code:\n\n```clojure\n(ns mystery)\n```"
          result (impl-code/extract-code-blocks text)]
      (is (nil? result)))))

(deftest ^{:stratum 0} invoke-with-llm-merges-submit-metadata-with-collected-files-test
  (testing "summary-only MCP submit does not hide files written by the agent"
    (let [submit-artifact {:code/summary "Updated transit store tests"
                           :code/tests-needed? true}
          collected-artifact {:code/files [{:path "test/transit_store_test.clj"
                                            :content "(ns transit-store-test)"
                                            :action :modify}]
                              :code/summary "fallback summary"
                              :code/language "clojure"
                              :code/tests-needed? false}
          response {:success true
                    :content "Run:\n```\nclojure -M:test\n```"
                    :tools-called ["Write" "mcp__context__submit"]
                    :tokens 13
                    :cost-usd 0.01}]
      (with-redefs [artifact-session/with-session
                    (fn [_context _session-fn]
                      {:llm-result response
                       :artifact submit-artifact
                       :worktree-artifacts nil
                       :context-misses nil
                       :pre-session-snapshot {}
                       :session-mode :worktree})
                    impl-collect/collect-session-artifact
                    (fn [& _] collected-artifact)]
        (let [result (#'impl/invoke-with-llm
                      nil "" "" {} {:execution/worktree-path "/tmp/worktree"}
                      nil nil [] {})
              artifact (:output result)]
          (is (response/success? result))
          (is (= "Updated transit store tests" (:code/summary artifact)))
          (is (true? (:code/tests-needed? artifact)))
          (is (= [{:path "test/transit_store_test.clj"
                   :content "(ns transit-store-test)"
                   :action :modify}]
                 (:code/files artifact))))))))

(deftest ^{:stratum 0} process-llm-response-rejects-metadata-only-submit-test
  (testing "MCP submit metadata cannot be replaced by final chat code blocks"
    (let [result (#'impl-response/process-llm-response
                  {:content "### src/incorrect.clj\n```clojure\n(ns incorrect)\n```"
                   :structured-artifact {:code/summary "Only metadata"}
                   :parsed-content nil
                   :derived-artifact {:code/files [{:path "src/incorrect.clj"
                                                    :content "(ns incorrect)"
                                                    :action :create}]}
                   :artifact-source :mcp
                   :tokens 21
                   :tools-called ["mcp__context__submit"]}
                  {}
                  nil
                  {})]
      (is (= :error (:status result)))
      (is (= :metadata-only-submit
             (get-in result [:error :data :reject/reason]))))))

(deftest ^{:stratum 0} process-llm-response-rejects-incident-shaped-submit-test
  (testing "summary-only submit plus a pathless final command block is rejected"
    (let [result (#'impl-response/process-llm-response
                  {:content "Run:\n```\nclojure -M:test -n ai.miniforge.artifact.protocols.impl.transit-store-test\n```"
                   :structured-artifact {:code/summary "Updated tests"
                                         :code/tests-needed? true}
                   :parsed-content nil
                   :derived-artifact nil
                   :artifact-source :mcp
                   :tokens 21
                   :tools-called ["Write" "mcp__context__submit"]}
                  {}
                  nil
                  {})]
      (is (= :error (:status result)))
      (is (= :metadata-only-submit
             (get-in result [:error :data :reject/reason])))
      (is (= :mcp
             (get-in result [:error :data :artifact-source]))))))

(deftest ^{:stratum 0} normalized-artifact-source-is-always-a-keyword-test
  (testing "valid artifact sources are preserved"
    (is (= :mcp (#'impl/normalized-artifact-source {:artifact-source :mcp}))))
  (testing "absent and malformed artifact sources become :none"
    (doseq [normalized [{}
                        {:artifact-source nil}
                        {:artifact-source false}
                        {:artifact-source "mcp"}
                        {:artifact-source 42}]]
      (is (= :none (#'impl/normalized-artifact-source normalized))))))

;; extract-language tests
(deftest ^{:stratum 0} extract-language-from-files-test
  (testing "detects clojure from .clj files"
    (let [files [{:path "src/core.clj" :content "" :action :create}
                 {:path "src/util.clj" :content "" :action :create}]]
      (is (string? (impl-code/extract-language files {})))))

  (testing "detects language from mixed extensions (most common wins)"
    (let [files [{:path "src/a.clj" :content "" :action :create}
                 {:path "src/b.clj" :content "" :action :create}
                 {:path "src/c.js" :content "" :action :create}]]
      ;; clj is more common, so should detect clojure
      (is (string? (impl-code/extract-language files {})))))

  (testing "context :language takes priority over file extensions"
    (let [files [{:path "src/core.clj" :content "" :action :create}]]
      (is (= "python" (impl-code/extract-language files {:language "python"})))))

  (testing "handles empty file list"
    (let [lang (impl-code/extract-language [] {})]
      (is (nil? lang))))

  (testing "handles files without extensions"
    (let [lang (impl-code/extract-language [{:path "Makefile" :content ""}] {})]
      (is (nil? lang)))))

;; validate-code-artifact edge cases
(deftest ^{:stratum 0} validate-missing-code-id-test
  (testing "fails validation without :code/id"
    (let [result (impl-code/validate-code-artifact
                  {:code/files [{:path "a.clj" :content "(ns a)" :action :create}]})]
      (is (not (:valid? result))))))

(deftest ^{:stratum 0} validate-empty-files-vector-test
  (testing "passes validation with empty file vector and valid id"
    (let [result (impl-code/validate-code-artifact
                  {:code/id (random-uuid) :code/files []})]
      (is (:valid? result)))))

(deftest ^{:stratum 0} validate-invalid-action-test
  (testing "fails validation with unknown action"
    (let [result (impl-code/validate-code-artifact
                  {:code/id (random-uuid)
                   :code/files [{:path "a.clj" :content "(ns a)" :action :unknown}]})]
      (is (not (:valid? result))))))

(deftest ^{:stratum 0} validate-missing-path-test
  (testing "fails validation with missing path"
    (let [result (impl-code/validate-code-artifact
                  {:code/id (random-uuid)
                   :code/files [{:content "(ns a)" :action :create}]})]
      (is (not (:valid? result))))))

(deftest ^{:stratum 0} validate-modify-with-content-test
  (testing "passes validation for :modify with non-empty content"
    (let [result (impl-code/validate-code-artifact
                  {:code/id (random-uuid)
                   :code/files [{:path "a.clj" :content "(ns a)" :action :modify}]})]
      (is (:valid? result)))))

(deftest ^{:stratum 0} validate-delete-with-empty-content-test
  (testing "passes validation for :delete with empty content"
    (let [result (impl-code/validate-code-artifact
                  {:code/id (random-uuid)
                   :code/files [{:path "a.clj" :content "" :action :delete}]})]
      (is (:valid? result)))))

;; repair-code-artifact tests
(deftest ^{:stratum 0} repair-adds-missing-id-test
  (testing "adds UUID when :code/id is missing"
    (let [artifact {:code/files [{:path "a.clj" :content "(ns a)" :action :create}]}
          result (impl-repair/repair-code-artifact artifact {:code/id "missing"} {})]
      (is (response/success? result))
      (is (uuid? (get-in result [:output :code/id]))))))

(deftest ^{:stratum 0} repair-adds-missing-files-vector-test
  (testing "adds empty files vector when nil"
    (let [artifact {:code/id (random-uuid) :code/files nil}
          result (impl-repair/repair-code-artifact artifact {} {})]
      (is (response/success? result))
      (is (vector? (get-in result [:output :code/files]))))))

(deftest ^{:stratum 0} repair-fills-empty-create-content-test
  (testing "fills empty content in :create files so repair returns a valid artifact"
    (let [artifact {:code/id (random-uuid)
                    :code/files [{:path "a.clj" :content "" :action :create}]}
          result (impl-repair/repair-code-artifact artifact {:files "empty"} {})]
      (is (response/success? result))
      (is (seq (get-in result [:output :code/files 0 :content])))
      (is (:valid? (impl-code/validate-code-artifact (:output result)))))))

(deftest ^{:stratum 0} repair-deduplicates-files-test
  (testing "keeps last occurrence of duplicate paths"
    (let [artifact {:code/id (random-uuid)
                    :code/files [{:path "a.clj" :content "(ns a-v1)" :action :create}
                                 {:path "b.clj" :content "(ns b)" :action :create}
                                 {:path "a.clj" :content "(ns a-v2)" :action :modify}]}
          result (impl-repair/repair-code-artifact artifact {} {})]
      (is (response/success? result))
      (let [files (get-in result [:output :code/files])
            paths (map :path files)]
        (is (= (count (distinct paths)) (count paths)))))))

(deftest ^{:stratum 0} repair-drops-nil-path-entries-test
  (testing "filters out file entries with nil path"
    (let [artifact {:code/id (random-uuid)
                    :code/files [{:path "a.clj" :content "(ns a)" :action :create}
                                 {:path nil :content "orphan" :action :create}]}
          result (impl-repair/repair-code-artifact artifact {} {})]
      (is (response/success? result))
      (is (= 1 (count (get-in result [:output :code/files])))))))

(deftest ^{:stratum 0} repair-adds-default-action-test
  (testing "adds :create action when missing"
    (let [artifact {:code/id (random-uuid)
                    :code/files [{:path "a.clj" :content "(ns a)"}]}
          result (impl-repair/repair-code-artifact artifact {} {})]
      (is (response/success? result))
      (is (= :create (get-in result [:output :code/files 0 :action]))))))

(deftest ^{:stratum 0} repair-adds-empty-content-when-nil-test
  (testing "adds empty string content when nil"
    (let [artifact {:code/id (random-uuid)
                    :code/files [{:path "a.clj" :content nil :action :delete}]}
          result (impl-repair/repair-code-artifact artifact {} {})]
      (is (response/success? result))
      (is (= "" (get-in result [:output :code/files 0 :content]))))))

(deftest ^{:stratum 0} repair-records-repairs-made-test
  (testing "records original errors when repairs were needed"
    (let [artifact {:code/files [{:path "a.clj" :content "(ns a)" :action :create}]}
          errors {:code/id "missing"}
          result (impl-repair/repair-code-artifact artifact errors {})]
      (is (some? (:repairs-made result))))))

(deftest ^{:stratum 0} repair-no-repairs-made-test
  (testing "no :repairs-made when artifact is already valid"
    (let [artifact {:code/id (random-uuid)
                    :code/files [{:path "a.clj" :content "(ns a)" :action :create}]}
          result (impl-repair/repair-code-artifact artifact {} {})]
      (is (nil? (:repairs-made result))))))

;; task->text with prior-attempts
(deftest ^{:stratum 0} task->text-prior-attempts-test
  (testing "includes retry warning with attempt number"
    (let [text (impl-prompt/task->text
                {:task/description "Do the thing"
                 :task/prior-attempts {:attempt-number 3
                                       :prior-error "Type mismatch on line 42"
                                       :instruction "Ensure types match"}})]
      (is (str/includes? text "RETRY"))
      (is (str/includes? text "Attempt 3"))
      (is (str/includes? text "Type mismatch on line 42"))
      (is (str/includes? text "Ensure types match"))))

  (testing "prior-attempts section appears before description"
    (let [text (impl-prompt/task->text
                {:task/description "Main task"
                 :task/prior-attempts {:attempt-number 2
                                       :prior-error "Error"
                                       :instruction "Fix it"}})]
      (is (< (str/index-of text "RETRY")
             (str/index-of text "Main task"))))))

(deftest ^{:stratum 0} task->text-non-string-non-map-test
  (testing "non-string, non-map values are stringified"
    (is (= "42" (impl-prompt/task->text 42)))
    (is (= ":keyword" (impl-prompt/task->text :keyword)))))

(deftest ^{:stratum 0} task->text-map-fallback-keys-test
  (testing "uses :description when :task/description is nil"
    (let [text (impl-prompt/task->text {:description "fallback desc"})]
      (is (= "fallback desc" text))))

  (testing "uses :content when both task/ and description are nil"
    (let [text (impl-prompt/task->text {:content "content desc"})]
      (is (= "content desc" text)))))

(deftest ^{:stratum 0} task->text-empty-map-test
  (testing "empty map is pr-str'd"
    (let [text (impl-prompt/task->text {})]
      (is (= "{}" text)))))

;; format-repo-map tests
(deftest ^{:stratum 0} format-repo-map-nil-test
  (testing "nil returns nil"
    (is (nil? (impl-prompt/format-repo-map nil)))))

(deftest ^{:stratum 0} format-repo-map-blank-test
  (testing "blank string returns nil"
    (is (nil? (impl-prompt/format-repo-map "")))
    (is (nil? (impl-prompt/format-repo-map "   ")))))

(deftest ^{:stratum 0} format-repo-map-with-content-test
  (testing "non-blank string returns formatted section with the content"
    (let [result (impl-prompt/format-repo-map "src/\n  core.clj\n  util.clj")]
      (is (string? result))
      (is (str/includes? result "src/"))
      (is (str/includes? result "core.clj")))))

;; format-existing-files tests
(deftest ^{:stratum 0} format-existing-files-nil-test
  (testing "nil returns nil"
    (is (nil? (impl-prompt/format-existing-files nil)))))

(deftest ^{:stratum 0} format-existing-files-empty-test
  (testing "empty seq returns nil"
    (is (nil? (impl-prompt/format-existing-files [])))))

(deftest ^{:stratum 0} format-existing-files-with-content-test
  (testing "formats files as markdown code blocks"
    (let [files [{:path "src/core.clj" :content "(ns core)"}]
          result (impl-prompt/format-existing-files files)]
      (is (string? result))
      (is (str/includes? result "src/core.clj"))
      (is (str/includes? result "(ns core)")))))

(deftest ^{:stratum 0} format-existing-files-truncated-test
  (testing "shows truncated indicator"
    (let [files [{:path "src/big.clj" :content "(ns big)" :truncated? true}]
          result (impl-prompt/format-existing-files files)]
      (is (str/includes? result "(truncated)")))))

;; code-summary edge cases
(deftest ^{:stratum 0} code-summary-empty-files-test
  (testing "handles empty file list"
    (let [summary (impl-code/code-summary {:code/id (random-uuid)
                                           :code/files []})]
      (is (= 0 (:file-count summary)))
      (is (= {} (:actions summary))))))

(deftest ^{:stratum 0} code-summary-nil-optional-fields-test
  (testing "handles nil optional fields gracefully"
    (let [summary (impl-code/code-summary {:code/id (random-uuid)
                                           :code/files [{:path "a.clj"
                                                         :content ""
                                                         :action :create}]})]
      (is (nil? (:language summary)))
      (is (nil? (:tests-needed? summary)))
      (is (= 0 (:dependencies-added summary))))))

;; total-lines edge cases
(deftest ^{:stratum 0} total-lines-empty-files-test
  (testing "zero for no files"
    (is (= 0 (impl-code/total-lines {:code/files []})))))

(deftest ^{:stratum 0} total-lines-single-line-test
  (testing "single line file counts as 1"
    (is (= 1 (impl-code/total-lines {:code/files [{:path "a.clj"
                                                   :content "single"
                                                   :action :create}]})))))

(deftest ^{:stratum 0} total-lines-all-deleted-test
  (testing "all deleted files produce 0 lines"
    (is (= 0 (impl-code/total-lines {:code/files [{:path "a.clj"
                                                   :content "should\nnot\ncount"
                                                   :action :delete}
                                                  {:path "b.clj"
                                                   :content "also\nnot"
                                                   :action :delete}]})))))

;; files-by-action edge cases
(deftest ^{:stratum 0} files-by-action-empty-test
  (testing "empty files produce empty groups"
    (let [grouped (impl-code/files-by-action {:code/files []})]
      (is (= {} grouped)))))

(deftest ^{:stratum 0} files-by-action-all-actions-test
  (testing "all three action types grouped correctly"
    (let [artifact {:code/files [{:path "a.clj" :content "" :action :create}
                                 {:path "b.clj" :content "" :action :modify}
                                 {:path "c.clj" :content "" :action :delete}
                                 {:path "d.clj" :content "" :action :create}]}
          grouped (impl-code/files-by-action artifact)]
      (is (= 2 (count (:create grouped))))
      (is (= 1 (count (:modify grouped))))
      (is (= 1 (count (:delete grouped)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.agent.implementer-extended-test)
  :leave-this-here)
