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
(ns ai.miniforge.agent.reviewer.prompts-test
  "Tests for `ai.miniforge.agent.reviewer.prompts` — extracted from
   `ai.miniforge.agent.reviewer-test` as part of the PR-E decomposition.

   Covers the pure-function prompt surface: `format-artifact-for-review`
   shape variants, `build-review-prompt` section rendering including
   the `## Scope` boundary, and the required-scope contract."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.prompts :as prompts]
   [ai.miniforge.agent.reviewer.prompts :as reviewer-prompts]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private passed-verify-results
  "Verify results as review passes them in :task/tests (built by
   `build-verify-review-input` in phase-software-factory's review): the
   metrics carry the test runner's raw output, as verify records it."
  {:phase/status  :completed
   :result/status :success
   :summary       "All 29073 test(s) passed"
   :metrics       {:pass-count  29073
                   :fail-count  0
                   :tokens      0
                   :test-output "Ran 29073 tests containing 81234 assertions. 0 failures, 0 errors."}})

(def ^{:stratum 0} ^:private evidence-heading
  "The heading of the section asking the review of a spec's change for evidence."
  "### Evidence for Each Criterion")

;------------------------------------------------------------------------------ format-artifact-for-review
(deftest ^{:stratum 0} format-artifact-for-review-test
  (testing "CodeArtifact with :code/files renders each file as a markdown block"
    (let [out (reviewer-prompts/format-artifact-for-review
               {:code/files [{:path "src/a.clj" :content "(def x 1)" :action :create}
                             {:path "src/b.clj" :content "(def y 2)" :action :modify}]})]
      (is (re-find #"### src/a\.clj \(create\)" out))
      (is (re-find #"### src/b\.clj \(modify\)" out))
      (is (re-find #"\(def x 1\)" out))
      (is (re-find #"\(def y 2\)" out))))

  (testing "missing :action defaults to :unknown"
    (let [out (reviewer-prompts/format-artifact-for-review
               {:code/files [{:path "p" :content "c"}]})]
      (is (re-find #"\(unknown\)" out))))

  (testing "a CodeArtifact that changed no files shows implement's summary and asks for the task to be checked"
    (let [out (reviewer-prompts/format-artifact-for-review
               {:code/files [] :code/summary "parse-diff already handles renames"})]
      (is (str/includes? out "No files changed."))
      (is (str/includes? out "parse-diff already handles renames"))
      (is (str/includes? out "find the code that meets it and the test that covers it"))
      (is (not (str/includes? out "###")))))

  (testing "an artifact without a summary says so"
    (is (str/includes? (reviewer-prompts/format-artifact-for-review {:code/files []})
                       "(Implement gave no summary.)")))

  (testing "plain string passes through unchanged"
    (is (= "literal artifact" (reviewer-prompts/format-artifact-for-review "literal artifact"))))

  (testing "other shapes round-trip via pr-str"
    (is (= "{:k 1}" (reviewer-prompts/format-artifact-for-review {:k 1})))))

;------------------------------------------------------------------------------ format-artifact-manifest (N12 §5 shed path)
(deftest ^{:stratum 0} format-artifact-manifest-test
  (testing "CodeArtifact renders each file as path + action + size, omitting the body"
    (let [out (reviewer-prompts/format-artifact-manifest
               {:code/files [{:path "src/a.clj" :content "(def x 1)" :action :create}
                             {:path "src/b.clj" :content "(def y 2)" :action :modify}]})]
      (is (re-find #"src/a\.clj \(create\) \(9 chars\)" out))
      (is (re-find #"src/b\.clj \(modify\) \(9 chars\)" out))
      ;; the inlined body is gone — only the manifest line remains
      (is (not (re-find #"\(def x 1\)" out)))
      (is (not (re-find #"```" out)))
      ;; and the reviewer is told how to fetch a body on demand
      (is (re-find #"context_read" out))))

  (testing "missing :action defaults to :unknown"
    (is (re-find #"\(unknown\)"
                 (reviewer-prompts/format-artifact-manifest
                  {:code/files [{:path "p" :content "c"}]}))))

  (testing "a CodeArtifact that changed no files has nothing to shed → the no-change text"
    (is (str/includes? (reviewer-prompts/format-artifact-manifest {:code/files []})
                       "No files changed.")))

  (testing "non-CodeArtifact shapes have nothing to shed → full rendering"
    (is (= "literal" (reviewer-prompts/format-artifact-manifest "literal")))
    (is (= "{:k 1}" (reviewer-prompts/format-artifact-manifest {:k 1})))))

;------------------------------------------------------------------------------ build-review-prompt — manifest artifact formatter
(deftest ^{:stratum 0} render-template-preserves-raw-prompt-content-test
  (testing "Selmer prompt rendering does not HTML-escape code, diffs, markdown, or EDN"
    (is (= "Review <src/a.clj> && {:ok? true}"
           (prompts/render-template "Review {{content}}"
                                    {:content "<src/a.clj> && {:ok? true}"})))))

(deftest ^{:stratum 0} build-review-prompt-manifest-arity-test
  (let [input {:task/title "T"
               :task/scope ["src"]
               :task/artifact {:code/files [{:path "src/a.clj"
                                             :content "(def x 1)"
                                             :action :modify}]}}]
    (testing "default arity inlines the file body"
      (let [prompt (reviewer-prompts/build-review-prompt input)]
        (is (re-find #"\(def x 1\)" prompt))))

    (testing "manifest arity sheds the body but keeps the path + context_read hint"
      (let [prompt (reviewer-prompts/build-review-prompt
                    input reviewer-prompts/format-artifact-manifest)]
        (is (re-find #"## Code to Review" prompt))
        (is (re-find #"src/a\.clj" prompt))
        (is (re-find #"context_read" prompt))
        (is (not (re-find #"\(def x 1\)" prompt)))))))

;------------------------------------------------------------------------------ build-review-prompt — section rendering
(deftest ^{:stratum 0} build-review-prompt-renders-scope-section-test
  (testing "Scope section appears with bulleted paths when scope is resolved"
    (let [prompt (reviewer-prompts/build-review-prompt
                  {:task/title "Test"
                   :task/intent {:type :refactor
                                 :scope ["components/foo/src" "components/bar/src"]}
                   :task/artifact {:code/files []}})]
      (is (re-find #"## Scope" prompt))
      (is (re-find #"- components/foo/src" prompt))
      (is (re-find #"- components/bar/src" prompt))
      (is (re-find #":review/out-of-scope-observations" prompt)
          "must instruct the LLM where to put out-of-scope findings")))

  (testing "Scope section says an unchanged in-scope file is not a finding and can be read"
    ;; The artifact carries only the files the change touched. Without this,
    ;; a reviewer reported planned files it could not see as missing, and the
    ;; implementer edited them only so they would appear in the review.
    (let [prompt (reviewer-prompts/build-review-prompt
                  {:task/title "Test"
                   :task/intent {:type :refactor
                                 :scope ["components/foo/src"]}
                   :task/artifact {:code/files [{:path "components/foo/src/a.clj"
                                                 :content "(def x 1)"
                                                 :action :modify}]}})]
      (is (re-find #"left unchanged" prompt))
      (is (re-find #"context_read" prompt)
          "the full-body prompt must name the read tool, not only the shed manifest")
      (is (re-find #"Do not ask for a file to be changed only so that it appears" prompt))))

  (testing "build-review-prompt raises when no scope signal is present"
    ;; PR #1039: missing scope is a programmer error, not a quiet fallback.
    (is (thrown? IllegalArgumentException
                 (reviewer-prompts/build-review-prompt
                  {:task/title "Test"
                   :task/intent "free-form prose"
                   :task/artifact {:code/files []}})))))

(deftest ^{:stratum 0} build-review-prompt-omits-empty-sections-test
  (let [prompt (reviewer-prompts/build-review-prompt
                {:task/title ""
                 :task/description ""
                 :task/intent ""
                 :task/constraints ""
                 :task/scope ["src"]
                 :task/artifact {:code/files []}})]
    (testing "blank title / description / intent / constraints don't emit their sections"
      (is (not (re-find #"## Task:"        prompt)))
      (is (not (re-find #"## Description"  prompt)))
      (is (not (re-find #"## Intent"       prompt)))
      (is (not (re-find #"## Constraints"  prompt))))
    (testing "core sections are still present"
      (is (re-find #"## Scope"          prompt))
      (is (re-find #"## Code to Review" prompt))))

  (testing "whitespace-only title / description are treated as blank (no empty section header)"
    ;; Regression: pre-fix `(when (seq title))` rendered "## Task: " for
    ;; a whitespace-only title because non-empty strings are truthy under
    ;; `seq`. All four optional sections now use str/blank? for parity.
    (let [prompt (reviewer-prompts/build-review-prompt
                  {:task/title "   "
                   :task/description "\t\n  "
                   :task/intent "   "
                   :task/constraints "  \n"
                   :task/scope ["src"]
                   :task/artifact {:code/files []}})]
      (is (not (re-find #"## Task:"       prompt)))
      (is (not (re-find #"## Description" prompt)))
      (is (not (re-find #"## Intent"      prompt)))
      (is (not (re-find #"## Constraints" prompt))))))

(deftest ^{:stratum 0} build-review-prompt-includes-tests-section-test
  (let [prompt (reviewer-prompts/build-review-prompt
                {:task/title "T"
                 :task/scope ["src"]
                 :task/artifact {:code/files []}
                 :task/tests "all 12 tests passed"})]
    (is (re-find #"## Test Results" prompt))
    (is (re-find #"all 12 tests passed" prompt))))

(deftest ^{:stratum 0} build-review-prompt-renders-codex-landings-before-code
  (let [prompt (reviewer-prompts/build-review-prompt
                {:task/title "t"
                 :task/description "d"
                 :task/scope ["src"]
                 :task/artifact {:code/files []}
                 :task/codex-landings "situation: quality-signal-might-be-lying\ncoverage: 4 landings"})]
    (is (re-find #"## Codex — worth attending to before you review" prompt))
    (is (re-find #"quality-signal-might-be-lying" prompt))
    (is (< (.indexOf ^String prompt "## Codex")
           (.indexOf ^String prompt "## Code to Review"))
        "worries render before the content they apply to")))

(deftest ^{:stratum 0} build-review-prompt-omits-codex-section-when-absent
  (let [prompt (reviewer-prompts/build-review-prompt
                {:task/title "t"
                 :task/description "d"
                 :task/scope ["src"]
                 :task/artifact {:code/files []}})]
    (is (not (re-find #"## Codex" prompt)))))

(deftest ^{:stratum 0} build-review-prompt-renders-acceptance-criteria-before-code
  (let [prompt-with (fn [criteria]
                      (reviewer-prompts/build-review-prompt
                       {:task/title "t"
                        :task/scope ["src"]
                        :task/artifact {:code/files []}
                        :task/acceptance-criteria criteria}))]
    (testing "given criteria → one bullet each, a later line indented, before the code"
      (let [prompt (prompt-with ["The gate passes" "A new test\ncovers `a<b`"])]
        (is (str/includes? prompt "## Acceptance Criteria"))
        (is (str/includes? prompt "\n- The gate passes\n- A new test\n  covers `a<b`\n"))
        (is (< (.indexOf ^String prompt "## Acceptance Criteria")
               (.indexOf ^String prompt "## Code to Review")))))
    (testing "given a criterion written as a map, as some specs do → a bullet with all of it"
      (is (str/includes? (prompt-with [{:criterion "It runs"}]) "\n- {:criterion \"It runs\"}\n")))
    (testing "given a scope too → its section excepts an unmet criterion, only when there are criteria"
      (is (str/includes? (prompt-with ["The gate passes"]) "criterion is the exception"))
      (is (not (str/includes? (prompt-with nil) "criterion is the exception"))))
    (testing "given none, blank ones or a scalar → no section"
      (doseq [criteria [nil [] ["  "] [:all] 3]]
        (is (not (str/includes? (prompt-with criteria) "## Acceptance Criteria")))))))

(deftest ^{:stratum 0} build-review-prompt-renders-gate-warnings-before-code
  (let [prompt-with (fn [gate-warnings]
                      (reviewer-prompts/build-review-prompt
                       {:task/title "t"
                        :task/scope ["src"]
                        :task/artifact {:code/files []}
                        :task/gate-warnings gate-warnings}))]
    (testing "given implement's gate warnings → each renders under its gate, before the code"
      (let [prompt (prompt-with
                    [{:gate :stale-references
                      :warnings [{:type :stale-reference :message "`:a/key` is still read by src/b.clj"}]}
                     {:gate :lint :warnings [{:message "unused binding x"}]}])]
        (is (str/includes? prompt "## Gate Warnings"))
        (is (str/includes? prompt "- [stale-references] `:a/key` is still read by src/b.clj"))
        (is (str/includes? prompt "- [lint] unused binding x"))
        (is (< (.indexOf ^String prompt "## Gate Warnings")
               (.indexOf ^String prompt "## Code to Review")))))
    (testing "given a warning whose message is the bare word → its files and
              matching lines still render, as in the implementer's prompt"
      (let [prompt (prompt-with
                    [{:gate :stale-references
                      :warnings [{:message "stale"
                                  :files ["src/b.clj"]
                                  :hits [{:file "src/b.clj" :line 3 :text "(:a/key m)"}]}]}])]
        (is (str/includes? prompt "- [stale-references] stale"))
        (is (str/includes? prompt "src/b.clj:3: (:a/key m)"))))
    (testing "given a warning from a result with no gate → it renders as unknown"
      (is (str/includes? (prompt-with [{:gate nil :warnings [{:message "orphan"}]}])
                         "- [unknown] orphan")))
    (testing "given no gate warnings → no section"
      (is (not (str/includes? (prompt-with []) "## Gate Warnings"))))))

(deftest ^{:stratum 0} build-review-prompt-renders-base-diff-before-code-test
  (let [diff        "@@ -1 +1 @@\n-(def x 1)\n+(def x 2)"
        prompt-with (fn [base-diff]
                      (reviewer-prompts/build-review-prompt
                       (cond-> {:task/title "t"
                                :task/scope ["src"]
                                :task/artifact {:code/files []}}
                         base-diff (assoc :task/base-diff base-diff))))]
    (testing "given the change's diff against its base → it renders, before the code"
      (let [prompt (prompt-with diff)]
        (is (str/includes? prompt "## Changes from Base"))
        (is (str/includes? prompt (str "```diff\n" diff "\n```")))
        (is (< (.indexOf ^String prompt "## Changes from Base")
               (.indexOf ^String prompt "## Code to Review")))))
    (testing "given no diff, or a blank one → no section"
      (is (not (str/includes? (prompt-with nil) "## Changes from Base")))
      (is (not (str/includes? (prompt-with " \n") "## Changes from Base"))))
    (testing "the system prompt tells the reviewer what the section means for a finding"
      (is (str/includes? @reviewer-prompts/reviewer-system-prompt
                         "`## Changes from Base`")))
    (testing "the system prompt keeps a finding the task's requirements ask to fix"
      (is (str/includes? @reviewer-prompts/reviewer-system-prompt
                         "description or acceptance criteria ask for those lines to change")))))

(def ^{:stratum 0} ^:private dependents-heading
  "The review prompt's heading over the plan's tasks that depend on the one
   under review."
  "## Tasks That Depend on This One")

(defn- ^{:stratum 0} prompt-with-dependents [dependents]
  (reviewer-prompts/build-review-prompt
   (cond-> {:task/title "t"
            :task/scope ["src"]
            :task/artifact {:code/files []}
            :task/acceptance-criteria ["The CLI compiles a remote document"]}
     dependents (assoc :task/dependent-tasks dependents))))

(deftest ^{:stratum 0} evidence-retry-prompt-names-each-finding-test
  (let [finding "Acceptance criterion 1 is not shown met: the review cites no evidence for it"
        prompt  (reviewer-prompts/evidence-retry-prompt
                 "the review prompt" "{:review/decision :approved}" [finding])]
    (is (str/starts-with? prompt "the review prompt"))
    (is (str/includes? prompt (str "- " finding "\n")))
    (is (str/includes? prompt "{:review/decision :approved}"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} build-review-prompt-asks-the-spec-review-for-evidence-test
  (let [prompt-with (fn [extra]
                      (reviewer-prompts/build-review-prompt
                       (merge {:task/title "t"
                               :task/scope ["src"]
                               :task/artifact {:code/files [{:path "src/a.clj" :action :modify
                                                             :content "(ns a)"}]}
                               :task/acceptance-criteria ["The gate passes" "It logs"]}
                              extra)))]
    (testing "given the spec's criteria → numbered, with the evidence section before the code"
      (let [prompt (prompt-with {:task/criteria-evidence? true})]
        (is (str/includes? prompt "\n1. The gate passes\n2. It logs\n"))
        (is (str/includes? prompt ":review/criteria-evidence"))
        (is (< (.indexOf ^String prompt evidence-heading)
               (.indexOf ^String prompt "## Code to Review")))))
    (testing "given a DAG task's criteria → bullets and no evidence section"
      (let [prompt (prompt-with {})]
        (is (str/includes? prompt "\n- The gate passes\n- It logs\n"))
        (is (not (str/includes? prompt evidence-heading)))))
    (testing "given the flag with no criteria → no evidence section"
      (is (not (str/includes? (prompt-with {:task/criteria-evidence? true
                                            :task/acceptance-criteria nil})
                              evidence-heading))))
    (testing "given the flag and a change that touched no file, as for a spec
              found already done → no evidence section"
      (is (not (str/includes? (prompt-with {:task/criteria-evidence? true
                                            :task/artifact {:code/files []}})
                              evidence-heading))))))

(deftest ^{:stratum 1} build-review-prompt-renders-dependent-tasks-before-code-test
  (testing "given the plan's tasks that depend on this one → each renders with
            its files and criteria, before the code"
    (let [prompt (prompt-with-dependents
                  [{:task/description "Add miniforge policy compile <url>"
                    :task/acceptance-criteria ["The command fetches the document"]
                    :task/exclusive-files ["bases/cli/src/policy.clj" "bases/cli/test/policy_test.clj"]}
                   {:task/description "Re-export the compiler"}
                   {:task/description nil}])]
      (is (str/includes? prompt dependents-heading))
      (is (str/includes? prompt (str "\n- Add miniforge policy compile <url>\n"
                                     "  Files: bases/cli/src/policy.clj, bases/cli/test/policy_test.clj\n"
                                     "  - The command fetches the document\n"
                                     "- Re-export the compiler\n")))
      (is (str/includes? prompt "is the exception that A path a\nlater task completes describes."))
      (is (< (.indexOf ^String prompt dependents-heading)
             (.indexOf ^String prompt "## Code to Review")))))
  (testing "given none → no section, and no exception for an unmet criterion"
    (doseq [prompt (map prompt-with-dependents [nil []])]
      (is (not (str/includes? prompt dependents-heading)))
      (is (not (str/includes? prompt "A path a")))))
  (testing "the system prompt keeps both rules where the list is absent"
    (is (str/includes? @reviewer-prompts/reviewer-system-prompt
                       "Without that list, as in the review of the whole run, both\n     rules stand."))))

(deftest ^{:stratum 1} build-review-prompt-shows-test-counts-without-runner-output-test
  (testing "given verify results whose metrics carry the runner output → the prompt shows the outcome and counts, not the output"
    (let [prompt (reviewer-prompts/build-review-prompt
                  {:task/title    "T"
                   :task/scope    ["src"]
                   :task/artifact {:code/files []}
                   :task/tests    passed-verify-results})]
      (is (str/includes? prompt (:summary passed-verify-results)))
      (is (str/includes? prompt (str ":pass-count " (get-in passed-verify-results [:metrics :pass-count]))))
      (is (not (str/includes? prompt (get-in passed-verify-results [:metrics :test-output]))))
      (is (not (str/includes? prompt ":test-output"))))))
