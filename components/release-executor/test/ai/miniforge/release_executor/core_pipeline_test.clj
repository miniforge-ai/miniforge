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
(ns ai.miniforge.release-executor.core-pipeline-test
  "Unit tests for release-executor core pipeline helpers, step functions,
   and execute-release-phase integration.

   In the environment model, files live in the executor worktree — no code
   artifact file writes. Tests use pre-provided :release-meta to skip LLM."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.core :as sut]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Test helpers
;; ============================================================================
(defn ^{:stratum 0} create-failing-mock-executor
  "Mock executor that always fails, used to reach a specific pipeline stage."
  []
  (reify
    dag/TaskExecutor
    (executor-type [_] :mock-failing)
    (available? [_] (dag/ok {:available? true}))
    (acquire-environment! [_ _ _] (dag/ok {:environment-id "mock-env"}))
    (execute! [_ _env-id _command _opts]
      (dag/ok {:exit-code 1 :stdout "" :stderr "mock error"}))
    (copy-to! [_ _ _ _] (dag/ok {}))
    (copy-from! [_ _ _ _] (dag/ok {}))
    (release-environment! [_ _] (dag/ok {:released? true}))
    (environment-status [_ _] (dag/ok {:status :running}))))

(def ^{:stratum 0} test-release-meta
  {:release/branch-name "mf/test-change-abc12345"
   :release/commit-message "Test change"
   :release/pr-title "Test change"
   :release/pr-description "## Summary\nTest change"
   :release/pr-body "## Summary\nTest change"})

(def ^{:stratum 0} agent-release-meta
  "Release metadata as the releaser agent returns it: its PR description has
   the sections the releaser prompt asks for (Summary, Why and Test plan, in
   that order)."
  {:release/pr-title       "feat: add y"
   :release/commit-message "feat: add y"
   :release/pr-description "## Summary\n\n- Adds Y\n\n## Why\n\nBecause X.\n\n## Test plan\n\n- [x] ran tests"})

(def ^{:stratum 0} two-code-artifacts
  "The code artifacts of a release from two tasks: one creates src/y.clj,
   the other modifies src/z.clj. The releaser agent sees only the first."
  [{:code/files [{:path "src/y.clj" :action :create}]}
   {:code/files [{:path "src/z.clj" :action :modify}]}])

(defn ^{:stratum 0} heading-count
  "How many `## <heading>` lines `md` has."
  [heading md]
  (count (re-seq (re-pattern (str "(?m)^##\\s+" heading "\\b")) md)))

(defn ^{:stratum 0} make-code-artifact
  "Create a minimal code artifact with files."
  [files]
  {:artifact/type :code
   :artifact/content {:code/id (random-uuid)
                      :code/files files}})

(defn ^{:stratum 0} make-workflow-state
  "Create a workflow state with artifacts."
  [artifacts & {:keys [description]
                :or {description "test task"}}]
  {:workflow/artifacts artifacts
   :workflow/spec {:spec/description description}})

;; ============================================================================
;; failed? and fail
;; ============================================================================
(deftest ^{:stratum 0} failed?-returns-false-for-normal-state
  (testing "state without :failure is not failed"
    (is (not (sut/failed? {:worktree-path "/tmp/foo"})))))

(deftest ^{:stratum 0} failed?-returns-true-for-failed-state
  (testing "state with :failure key is failed"
    (is (sut/failed? {:failure {:type :test :message "boom"}}))))

(deftest ^{:stratum 0} fail-adds-failure-map
  (testing "fail sets :failure with type and message"
    (let [result (sut/fail {} :test-error "something broke")]
      (is (sut/failed? result))
      (is (= :test-error (get-in result [:failure :type])))
      (is (= "something broke" (get-in result [:failure :message]))))))

(deftest ^{:stratum 0} fail-with-hint
  (testing "fail can include a hint"
    (let [result (sut/fail {} :auth-error "not logged in" :hint "Run: gh auth login")]
      (is (= "Run: gh auth login" (get-in result [:failure :hint]))))))

(deftest ^{:stratum 0} fail-without-hint-has-no-hint-key
  (testing "fail without hint omits :hint from failure map"
    (let [result (sut/fail {} :some-error "msg")]
      (is (not (contains? (:failure result) :hint))))))

(deftest ^{:stratum 0} extract-code-artifacts-from-type
  (testing "extracts content from :type :code"
    (let [artifacts [{:type :code :content {:code/files [{:path "b.clj" :action :modify}]}}]
          result (sut/extract-code-artifacts artifacts)]
      (is (= 1 (count result)))
      (is (= [{:path "b.clj" :action :modify}]
             (:code/files (first result)))))))

(deftest ^{:stratum 0} extract-code-artifacts-empty-list
  (testing "empty artifact list returns empty seq"
    (is (empty? (sut/extract-code-artifacts [])))))

(deftest ^{:stratum 0} extract-code-artifacts-nil-content-filtered
  (testing "artifacts with nil content are filtered out"
    (let [artifacts [{:artifact/type :code :artifact/content nil}]
          result (sut/extract-code-artifacts artifacts)]
      (is (empty? result)))))

;; ============================================================================
;; extract-workflow-data
;; ============================================================================
(deftest ^{:stratum 0} extract-workflow-data-separates-reviews-and-tests
  (testing "returns a map with :review-artifacts and :test-artifacts"
    (let [artifacts [{:artifact/type :review :artifact/content {:review/summary "good"}}
                     {:artifact/type :test :artifact/content {:test/results :passed}}
                     {:artifact/type :code :artifact/content {:code/files []}}]
          result (sut/extract-workflow-data artifacts)]
      (is (= 1 (count (:review-artifacts result))))
      (is (= 1 (count (:test-artifacts result))))
      (is (= "good" (:review/summary (first (:review-artifacts result)))))
      (is (= :passed (:test/results (first (:test-artifacts result))))))))

(deftest ^{:stratum 0} extract-workflow-data-empty-artifacts
  (testing "empty artifacts produce empty review and test lists"
    (let [result (sut/extract-workflow-data [])]
      (is (empty? (:review-artifacts result)))
      (is (empty? (:test-artifacts result))))))

;; ============================================================================
;; step-validate-inputs
;; ============================================================================
(deftest ^{:stratum 0} step-validate-inputs-already-failed-passes-through
  (testing "already-failed state is returned unchanged"
    (let [state {:failure {:type :prior :message "earlier"}}]
      (is (= state (sut/step-validate-inputs state))))))

(deftest ^{:stratum 0} step-validate-inputs-missing-worktree-path
  (testing "fails when :worktree-path is absent"
    (let [state {:executor :some-executor :environment-id "env-1"}
          result (sut/step-validate-inputs state)]
      (is (sut/failed? result))
      (is (= :missing-worktree-path (get-in result [:failure :type]))))))

(deftest ^{:stratum 0} step-validate-inputs-missing-executor
  (testing "fails when :executor is absent"
    (let [state {:worktree-path "/tmp/wt" :environment-id "env-1"}
          result (sut/step-validate-inputs state)]
      (is (sut/failed? result))
      (is (= :missing-executor (get-in result [:failure :type]))))))

(deftest ^{:stratum 0} step-validate-inputs-missing-environment-id
  (testing "fails when :environment-id is absent"
    (let [state {:worktree-path "/tmp/wt" :executor :some-executor}
          result (sut/step-validate-inputs state)]
      (is (sut/failed? result))
      (is (= :missing-environment-id (get-in result [:failure :type]))))))

(deftest ^{:stratum 0} step-validate-inputs-valid-state-passes
  (testing "state with worktree-path, executor, and environment-id passes"
    (let [state {:worktree-path "/tmp/wt"
                 :executor :some-executor
                 :environment-id "env-1"}
          result (sut/step-validate-inputs state)]
      (is (not (sut/failed? result))))))

;; ============================================================================
;; step-check-gh-auth
;; ============================================================================
(deftest ^{:stratum 0} step-check-gh-auth-skipped-when-not-creating-pr
  (testing "gh auth check is skipped when create-pr? is false"
    (let [state {:create-pr? false}
          result (sut/step-check-gh-auth state)]
      (is (not (sut/failed? result))))))

(deftest ^{:stratum 0} step-check-gh-auth-skipped-when-already-failed
  (testing "already-failed state passes through"
    (let [state {:failure {:type :prior :message "x"} :create-pr? true}]
      (is (sut/failed? (sut/step-check-gh-auth state))))))

;; ============================================================================
;; step-generate-metadata
;; ============================================================================
(deftest ^{:stratum 0} step-generate-metadata-already-failed-passes-through
  (testing "already-failed state passes through"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-generate-metadata state))))))

(deftest ^{:stratum 0} step-generate-metadata-generates-fallback
  (testing "generates fallback metadata when no release-meta or releaser"
    (let [state {:code-artifacts [{:code/files [{:path "a.clj" :action :create}]}]
                 :task-description "Add feature X"
                 :context {}}
          result (sut/step-generate-metadata state)]
      (is (not (sut/failed? result)))
      (is (contains? (:release-meta result) :release/branch-name))
      (is (= "Add feature X" (:release/pr-title (:release-meta result)))))))

(deftest ^{:stratum 0} step-generate-metadata-with-workflow-data
  (testing "workflow-data review artifacts appear in generated metadata"
    (let [state {:code-artifacts [{:code/files [{:path "a.clj" :action :create}]}]
                 :task-description "Fix"
                 :context {}
                 :workflow-data {:review-artifacts
                                 [{:review/summary "Clean code"
                                   :review/decision :approved}]}}
          result (sut/step-generate-metadata state)
          body (get-in result [:release-meta :release/pr-body])]
      (is (str/includes? body "## Review"))
      (is (str/includes? body "Clean code")))))

(deftest ^{:stratum 0} step-generate-metadata-threads-answer-channel
  (testing "§7.7.2: the releaser's recorded answers + answer-log land on state"
    (let [releaser {:invoke-fn (fn [_ctx _input]
                                 {:status :success
                                  :output {:release/branch-name "mf/x"
                                           :release/pr-title "T"
                                           :release/commit-message "t"}
                                  :codex-answers [{:peg-id "p" :answer "yes"}]
                                  :codex-answer-log :recorded})}
          state {:code-artifacts [{:code/files [{:path "a.clj" :action :create}]}]
                 :task-description "X"
                 :releaser releaser
                 :context {:llm-backend :mock}}
          result (sut/step-generate-metadata state)]
      (is (not (sut/failed? result)))
      (is (= [{:peg-id "p" :answer "yes"}] (:codex-answers result)))
      (is (= :recorded (:codex-answer-log result))))))

;; ============================================================================
;; step-stage-dirty-files — passes through failure
;; ============================================================================
(deftest ^{:stratum 0} step-stage-dirty-files-already-failed-passes-through
  (testing "already-failed state passes through"
    (let [state {:failure {:type :branch-create-failed :message "nope"}}]
      (is (= state (sut/step-stage-dirty-files state))))))

;; ============================================================================
;; step-validate-diff
;; ============================================================================
(deftest ^{:stratum 0} step-validate-diff-already-failed-passes-through
  (testing "already-failed state passes through"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-validate-diff state))))))

(deftest ^{:stratum 0} step-validate-diff-nil-stats-fails
  (testing "nil diff-stats causes destructive-diff failure instead of silent bypass"
    (with-redefs [sandbox/diff-stats-range  (fn [& _] nil)
                  sandbox/count-test-defs-range (fn [& _] {:added 1 :removed 0})]
      (let [state {:host-mode? false
                   :worktree-path "/tmp/fake"
                   :executor :mock
                   :environment-id "env-1"
                   :base-branch "main"
                   :write-metrics {:preexisting-commits true}}
            result (sut/step-validate-diff state)]
        (is (sut/failed? result))
        (is (= :destructive-diff (get-in result [:failure :type])))))))

(deftest ^{:stratum 0} step-validate-diff-nil-test-counts-fails
  (testing "nil test-counts causes destructive-diff failure instead of silent bypass"
    (with-redefs [sandbox/diff-stats-range  (fn [& _] {:additions 5 :deletions 2})
                  sandbox/count-test-defs-range (fn [& _] nil)]
      (let [state {:host-mode? false
                   :worktree-path "/tmp/fake"
                   :executor :mock
                   :environment-id "env-1"
                   :base-branch "main"
                   :write-metrics {:preexisting-commits true}}
            result (sut/step-validate-diff state)]
        (is (sut/failed? result))
        (is (= :destructive-diff (get-in result [:failure :type])))))))

;; ============================================================================
;; pipeline->result
;; ============================================================================
(deftest ^{:stratum 0} pipeline-result-on-failure
  (testing "failure state produces phase-failure result"
    (let [state {:failure {:type :branch-create-failed
                           :message "could not create branch"
                           :hint "check git"}
                 :write-metrics {:files-written 2}}
          result (sut/pipeline->result state)]
      (is (not (:success? result)))
      (is (= [] (:artifacts result)))
      (is (seq (:errors result)))
      (is (= :branch-create-failed (:type (first (:errors result)))))
      (is (= {:files-written 2} (:metrics result))))))

(deftest ^{:stratum 0} pipeline-result-on-success
  (testing "success state produces phase-success result with metrics"
    (let [artifact {:artifact/id (random-uuid) :artifact/type :release}
          state {:release-artifact artifact
                 :write-metrics {:files-written 3 :files-modified 1}
                 :branch "mf/test"
                 :commit-sha "abc123"
                 :pr-number 42
                 :pr-url "https://github.com/o/r/pull/42"}
          result (sut/pipeline->result state)]
      (is (:success? result))
      (is (= [artifact] (:artifacts result)))
      (is (= [] (:errors result)))
      (is (= 3 (get-in result [:metrics :files-written])))
      (is (= 42 (get-in result [:metrics :pr-number])))
      (is (= "abc123" (get-in result [:metrics :commit-sha])))
      (is (= "mf/test" (get-in result [:metrics :branch]))))))

(deftest ^{:stratum 0} pipeline-result-carries-answer-channel
  (testing "§7.7.2 answer-channel keys ride success and failure results"
    (let [base {:codex-answers [{:peg-id "p" :answer "no"}]
                :codex-answer-log :recorded}
          success (sut/pipeline->result
                   (merge base {:release-artifact {:artifact/id (random-uuid)}
                                :write-metrics {}}))
          failure (sut/pipeline->result
                   (merge base {:failure {:type :push-failed :message "x"}}))]
      (is (= [{:peg-id "p" :answer "no"}] (:codex-answers success)))
      (is (= :recorded (:codex-answer-log success)))
      (is (= [{:peg-id "p" :answer "no"}] (:codex-answers failure))
          "a failed release whose releaser answered still carries the record")
      (is (= :recorded (:codex-answer-log failure))))))

(deftest ^{:stratum 0} pipeline-result-failure-without-metrics
  (testing "failure without write-metrics uses empty map"
    (let [state {:failure {:type :no-files-to-stage :message "empty"}}
          result (sut/pipeline->result state)]
      (is (not (:success? result)))
      (is (= {} (:metrics result))))))

(deftest ^{:stratum 0} pipeline-result-success-nil-pr-fields
  (testing "success without PR fields has nil pr-number and pr-url"
    (let [state {:release-artifact {:artifact/type :release}
                 :write-metrics {}
                 :branch "mf/test"
                 :commit-sha "def456"}
          result (sut/pipeline->result state)]
      (is (:success? result))
      (is (nil? (get-in result [:metrics :pr-number])))
      (is (nil? (get-in result [:metrics :pr-url]))))))

(deftest ^{:stratum 0} execute-release-phase-extracts-workflow-data
  (testing "review and test artifacts are extracted from workflow state"
    ;; step-generate-metadata uses workflow-data before any executor call
    (let [state {:code-artifacts []
                 :task-description "Test task"
                 :context {}
                 :workflow-data {:review-artifacts
                                 [{:review/summary "Excellent code"
                                   :review/decision :approved}]}}
          result (sut/step-generate-metadata state)
          body (get-in result [:release-meta :release/pr-body])]
      ;; Review content appears in the generated PR body
      (is (str/includes? body "Excellent code")))))

;; ============================================================================
;; step-commit / step-push / step-create-pr — pass through failure
;; ============================================================================
(deftest ^{:stratum 0} step-commit-already-failed
  (testing "already-failed state passes through commit"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-commit state))))))

(deftest ^{:stratum 0} step-push-already-failed
  (testing "already-failed state passes through push"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-push state))))))

(deftest ^{:stratum 0} step-push-skipped-when-not-creating-pr
  (testing "push is skipped when create-pr? is false"
    (let [state {:create-pr? false :branch "mf/test"}
          result (sut/step-push state)]
      (is (not (sut/failed? result))))))

(deftest ^{:stratum 0} step-create-pr-already-failed
  (testing "already-failed state passes through PR creation"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (pipeline/step-create-pr state))))))

(deftest ^{:stratum 0} step-create-pr-skipped-when-not-creating-pr
  (testing "PR creation is skipped when create-pr? is false"
    (let [state {:create-pr? false}
          result (pipeline/step-create-pr state)]
      (is (not (sut/failed? result))))))

(deftest ^{:stratum 0} step-create-pr-uses-rich-pr-body-test
  (testing "PR creation uses :release/pr-body instead of the short description"
    (let [seen-payload (atom nil)]
      (with-redefs [sandbox/find-pr! (constantly {:success? true :pr nil})
                    sandbox/create-pr!
                    (fn [_exec _env-id payload _opts]
                      (reset! seen-payload payload)
                      {:success? true
                       :pr-number 42
                       :pr-url "https://github.com/org/repo/pull/42"})]
        (pipeline/step-create-pr
         {:create-pr? true
          :base-branch "main"
          :executor :mock
          :environment-id "env-1"
          :release-meta {:release/pr-title "feat: test"
                         :release/pr-description "Short summary"
                         :release/pr-body "# Rich Body\n\n## Summary\nDetailed"}})
        ;; Assert the rich :release/pr-body is used (not the short description).
        ;; with-provenance prepends a YAML frontmatter block, so match on
        ;; inclusion rather than equality — the frontmatter is orthogonal here.
        (is (clojure.string/includes? (:body @seen-payload)
                                      "# Rich Body\n\n## Summary\nDetailed"))
        (is (not (clojure.string/includes? (:body @seen-payload) "Short summary")))))))

;; ============================================================================
;; step-build-artifact
;; ============================================================================
(deftest ^{:stratum 0} step-build-artifact-already-failed
  (testing "already-failed state passes through artifact building"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-build-artifact state))))))

;; ============================================================================
;; step-save-artifact
;; ============================================================================
(deftest ^{:stratum 0} step-save-artifact-already-failed
  (testing "already-failed state passes through artifact saving"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-save-artifact state))))))

(deftest ^{:stratum 0} step-save-artifact-without-store
  (testing "gracefully handles nil artifact store"
    (let [state {:release-artifact {:artifact/type :release}}]
      (is (not (sut/failed? (sut/step-save-artifact state)))))))

;; ============================================================================
;; step-create-branch — passes through failure
;; ============================================================================
(deftest ^{:stratum 0} step-create-branch-already-failed
  (testing "already-failed state passes through branch creation"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-create-branch state))))))

;; ============================================================================
;; PR doc generation tests
;; ============================================================================
(deftest ^{:stratum 0} pr-doc-filename-test
  (testing "generates date-prefixed slugified filename"
    (let [before (java.time.LocalDate/now)
          filename (#'sut/pr-doc-filename "feat: add auth middleware")
          after (java.time.LocalDate/now)]
      ;; The date can change between sampling the clock and generating the name.
      (is (some #(= filename (str % "-feat-add-auth-middleware.md")) [before after]))
      (is (str/ends-with? filename ".md"))
      (is (str/includes? filename "feat-add-auth-middleware"))))

  (testing "handles nil title"
    (let [filename (#'sut/pr-doc-filename nil)]
      (is (str/ends-with? filename ".md"))
      (is (str/includes? filename "untitled")))))

(deftest ^{:stratum 0} render-pr-doc-test
  (testing "renders markdown with YAML attribution header"
    (let [doc (#'sut/render-pr-doc
               {:release/pr-title "feat: add auth"
                :release/pr-description "## Summary\nAdded auth."
                :release/commit-message "feat: add auth"}
               {:pr-number 42
                :pr-url "https://github.com/org/repo/pull/42"
                :branch "feat/add-auth"})]
      (is (str/includes? doc "Christopher Lester"))
      (is (str/includes? doc "# feat: add auth"))
      (is (str/includes? doc "#42"))
      (is (str/includes? doc "feat/add-auth"))
      (is (str/includes? doc "## Summary"))))

  (testing "renders without PR info when not available"
    (let [doc (#'sut/render-pr-doc
               {:release/pr-title "fix: bug"
                :release/pr-description "Fixed it."
                :release/commit-message "fix: bug"}
               {:pr-number nil :pr-url nil :branch nil})]
      (is (str/includes? doc "# fix: bug"))
      (is (str/includes? doc "Fixed it."))))

  (testing "step-write-pr-doc passes through on failure"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-write-pr-doc state))))))

(deftest ^{:stratum 0} step-write-pr-doc-writes-relative-path-test
  (testing "write-file! receives a relative docs/pull-requests path, never absolute"
    (let [seen-path (atom :unset)]
      (with-redefs [sandbox/write-file! (fn [_exec _env path _content]
                                          (reset! seen-path path)
                                          {:success? true})
                    sandbox/exec! (fn [& _] {:success? true :output ""})]
        (let [result (sut/step-write-pr-doc
                      {:create-pr? true
                       :worktree-path "/abs/host/worktree"
                       :executor :mock
                       :environment-id "env-1"
                       :branch "mf/feature"
                       :release-meta {:release/pr-title "feat: add thing"}})]
          (is (not (sut/failed? result)))
          (is (string? @seen-path) "write-file! must have been called")
          (is (not (str/starts-with? @seen-path "/"))
              "path must be relative — absolute paths are rejected by the sandbox")
          (is (not (str/includes? @seen-path "/abs/host/worktree"))
              "path must not embed the host worktree-path")
          (is (str/starts-with? @seen-path "docs/pull-requests/")
              "doc lands under docs/pull-requests/ relative to the container workdir"))))))

(deftest ^{:stratum 0} test-the-sandbox-pr-doc-push-leaves-submodules-alone
  (doseq [[label step] [["step-write-pr-doc" sut/step-write-pr-doc]
                        ["step-generate-pr-doc" sut/step-generate-pr-doc]]]
    (testing (str label ": given a sandbox release with a PR → its one push is a force push that leaves submodules
                  alone")
      (let [cmds (atom [])]
        (with-redefs [sandbox/write-file! (fn [& _] {:success? true})
                      sandbox/exec!       (fn [_ _ cmd & _] (swap! cmds conj cmd) {:success? true :output ""})]
          (step {:create-pr?     true
                 :executor       :mock
                 :environment-id "env-1"
                 :branch         "mf/feature"
                 :pr-number      7
                 :pr-url         "https://github.com/o/r/pull/7"
                 :release-meta   {:release/pr-title "feat: add thing"}}))
        (is (= ["git push --force-with-lease --recurse-submodules=no"]
               (filter #(str/starts-with? % "git push") @cmds)))))))

;; ============================================================================
;; format-files-changed
;; ============================================================================
(deftest ^{:stratum 0} format-files-changed-test
  (testing "formats code artifact files as markdown bullet list"
    (let [artifacts [{:code/files [{:path "src/foo.clj" :action :create}
                                   {:path "src/bar.clj" :action :modify}]}]
          result (#'sut/format-files-changed artifacts)]
      (is (str/includes? result "- `src/foo.clj` (create)"))
      (is (str/includes? result "- `src/bar.clj` (modify)"))))

  (testing "returns placeholder when no files"
    (let [result (#'sut/format-files-changed [])]
      (is (str/includes? result "No file changes recorded"))))

  (testing "handles multiple artifacts"
    (let [artifacts [{:code/files [{:path "a.clj" :action :create}]}
                     {:code/files [{:path "b.clj" :action :delete}]}]
          result (#'sut/format-files-changed artifacts)]
      (is (str/includes? result "- `a.clj` (create)"))
      (is (str/includes? result "- `b.clj` (delete)")))))

;; ============================================================================
;; format-test-results
;; ============================================================================
(deftest ^{:stratum 0} format-test-results-test
  (testing "formats test artifact with result, counts, and summary"
    (let [artifacts [{:test/results :passed
                      :test/total 10
                      :test/passed 10
                      :test/failed 0
                      :test/summary "All tests green."}]
          result (#'sut/format-test-results artifacts)]
      (is (str/includes? result "**Result**: passed"))
      (is (str/includes? result "**Passed**: 10/10"))
      (is (str/includes? result "All tests green."))))

  (testing "includes failed count when failures exist"
    (let [artifacts [{:test/results :failed
                      :test/total 10
                      :test/passed 8
                      :test/failed 2}]
          result (#'sut/format-test-results artifacts)]
      (is (str/includes? result "**Result**: failed"))
      (is (str/includes? result "8/10"))
      (is (str/includes? result "2 failed"))))

  (testing "returns placeholder when no test artifacts"
    (let [result (#'sut/format-test-results [])]
      (is (str/includes? result "No test artifacts available"))))

  (testing "uses latest artifact when multiple present"
    (let [artifacts [{:test/results :failed :test/summary "First run"}
                     {:test/results :passed :test/summary "Retry succeeded"}]
          result (#'sut/format-test-results artifacts)]
      (is (str/includes? result "**Result**: passed"))
      (is (str/includes? result "Retry succeeded")))))

;; ============================================================================
;; format-review-decision
;; ============================================================================
(deftest ^{:stratum 0} format-review-decision-test
  (testing "formats review decision and summary"
    (let [artifacts [{:review/decision :approved
                      :review/summary "Clean code, well-structured."}]
          result (#'sut/format-review-decision artifacts)]
      (is (str/includes? result "**Decision**: approved"))
      (is (str/includes? result "Clean code, well-structured."))))

  (testing "formats rejected review"
    (let [artifacts [{:review/decision :rejected
                      :review/summary "Missing error handling."}]
          result (#'sut/format-review-decision artifacts)]
      (is (str/includes? result "**Decision**: rejected"))
      (is (str/includes? result "Missing error handling."))))

  (testing "returns placeholder when no review artifacts"
    (let [result (#'sut/format-review-decision [])]
      (is (str/includes? result "No review artifacts available"))))

  (testing "handles review with decision but no summary"
    (let [artifacts [{:review/decision :approved}]
          result (#'sut/format-review-decision artifacts)]
      (is (str/includes? result "**Decision**: approved"))
      (is (not (str/includes? result "null"))))))

;; ============================================================================
;; render-pr-doc-full
;; ============================================================================
(deftest ^{:stratum 0} render-pr-doc-full-test
  (testing "renders comprehensive doc with all sections"
    (let [doc (#'sut/render-pr-doc-full
               {:release/pr-title "feat: add auth"
                :release/pr-description "Added authentication middleware."
                :release/commit-message "feat: add auth"}
               {:pr-number 42
                :pr-url "https://github.com/org/repo/pull/42"
                :branch "mf/feat-add-auth"}
               [{:code/files [{:path "src/auth.clj" :action :create}
                              {:path "src/middleware.clj" :action :modify}]}]
               {:review-artifacts [{:review/decision :approved
                                    :review/summary "Looks good."}]
                :test-artifacts [{:test/results :passed
                                  :test/total 5
                                  :test/passed 5
                                  :test/failed 0
                                  :test/summary "All pass."}]})]
      ;; Header
      (is (str/includes? doc "Christopher Lester"))
      (is (str/includes? doc "# feat: add auth"))
      ;; PR info
      (is (str/includes? doc "#42"))
      (is (str/includes? doc "mf/feat-add-auth"))
      ;; Summary
      (is (str/includes? doc "## Summary"))
      (is (str/includes? doc "Added authentication middleware."))
      ;; Files Changed
      (is (str/includes? doc "## Files Changed"))
      (is (str/includes? doc "- `src/auth.clj` (create)"))
      (is (str/includes? doc "- `src/middleware.clj` (modify)"))
      ;; Test Results
      (is (str/includes? doc "## Test Results"))
      (is (str/includes? doc "**Result**: passed"))
      (is (str/includes? doc "5/5"))
      ;; Review Decision
      (is (str/includes? doc "## Review Decision"))
      (is (str/includes? doc "**Decision**: approved"))
      (is (str/includes? doc "Looks good."))))

  (testing "renders with missing optional data"
    (let [doc (#'sut/render-pr-doc-full
               {:release/pr-title "fix: bug"
                :release/commit-message "fix: bug"}
               {:pr-number nil :pr-url nil :branch nil}
               []
               {})]
      (is (str/includes? doc "# fix: bug"))
      (is (str/includes? doc "## Summary"))
      (is (str/includes? doc "No summary available"))
      (is (str/includes? doc "## Files Changed"))
      (is (str/includes? doc "No file changes recorded"))
      (is (str/includes? doc "## Test Results"))
      (is (str/includes? doc "No test artifacts available"))
      (is (str/includes? doc "## Review Decision"))
      (is (str/includes? doc "No review artifacts available")))))

;; ============================================================================
;; step-generate-pr-doc
;; ============================================================================
(deftest ^{:stratum 0} step-generate-pr-doc-already-failed
  (testing "already-failed state passes through"
    (let [state {:failure {:type :prior :message "x"}}]
      (is (= state (sut/step-generate-pr-doc state))))))

(deftest ^{:stratum 0} step-generate-pr-doc-skipped-when-not-creating-pr
  (testing "skipped when create-pr? is false"
    (let [state {:create-pr? false}
          result (sut/step-generate-pr-doc state)]
      (is (not (sut/failed? result))))))

(deftest ^{:stratum 0} step-generate-pr-doc-writes-relative-path-test
  ;; The 2026-06-15 rn-03 dogfood logged `pr-doc-generation-failed - Path
  ;; traversal rejected: sandbox path must be relative` on every release: the
  ;; step passed an ABSOLUTE `worktree-path/docs/...` to sandbox/write-file!,
  ;; but sandbox path validation rejects any leading `/`. The doc must be
  ;; written with a path relative to the container workdir (the git add already
  ;; uses rel-path). Pin the contract so the regression cannot return.
  (testing "write-file! receives a relative docs/pull-requests path, never absolute"
    (let [seen-path (atom :unset)]
      (with-redefs [sandbox/write-file! (fn [_exec _env path _content]
                                          (reset! seen-path path)
                                          {:success? true})
                    sandbox/exec! (fn [& _] {:success? true :output ""})]
        (let [result (sut/step-generate-pr-doc
                      {:create-pr? true
                       :worktree-path "/abs/host/worktree"
                       :executor :mock
                       :environment-id "env-1"
                       :branch "mf/feature"
                       :release-meta {:release/pr-title "feat: add thing"}})]
          (is (not (sut/failed? result)))
          (is (string? @seen-path) "write-file! must have been called")
          (is (not (str/starts-with? @seen-path "/"))
              "path must be relative — absolute paths are rejected by the sandbox")
          (is (not (str/includes? @seen-path "/abs/host/worktree"))
              "path must not embed the host worktree-path")
          (is (str/starts-with? @seen-path "docs/pull-requests/")
              "doc lands under docs/pull-requests/ relative to the container workdir")
          (is (= @seen-path (:pr-doc-path result))
              "the written path is the rel-path recorded on state"))))))

;; ============================================================================
;; render-pr-body-fallback — GitHub PR body, NOT the docs-file
;;
;; The 2026-05-19 dogfood produced PRs whose GitHub body was the docs-file
;; content (HTML copyright header, `_No test artifacts available._` placeholder
;; strings, summary that just repeated the title). Two surfaces had been
;; conflated. These tests pin them apart: the fallback renderer produces a
;; reviewer-facing body, omits empty sections instead of padding them, and
;; never includes the HTML copyright header.
(deftest ^{:stratum 0} render-pr-body-fallback-omits-html-copyright-header-test
  (testing "the body fallback must not start with HTML comments — those belong in the docs file, not in the GitHub PR description"
    (let [body (#'sut/render-pr-body-fallback
                {:release/pr-title "fix: X" :release/pr-description "Fixed X."}
                [{:code/files [{:path "src/a.clj" :action :modify}]}]
                {})]
      ;; Two structural markers uniquely identify the docs-file preamble.
      ;; Don't pin on author-name strings — those rot if the header changes.
      (is (not (str/includes? body "<!--"))
          "no HTML copyright preamble in PR body — that template is the docs/pull-requests/ file")
      (is (not (str/includes? body "Copyright 2025-2026"))
          "no copyright line in PR body — it's a docs-file marker"))))

(deftest ^{:stratum 0} render-pr-body-fallback-omits-placeholder-sections-test
  (testing "no `_No X available._` strings in the PR body when the source data is absent"
    ;; Reviewers reading the GitHub PR shouldn't see "No test artifacts available."
    ;; — that placeholder pads the docs file (committed to repo for browsing)
    ;; but is noise in a PR description. Better to drop the section entirely.
    (let [body (#'sut/render-pr-body-fallback
                {:release/pr-title "fix: X" :release/pr-description "Fixed X."}
                [{:code/files [{:path "src/a.clj" :action :modify}]}]
                {})]
      (is (not (str/includes? body "No test artifacts available")))
      (is (not (str/includes? body "No review artifacts available")))
      (is (not (str/includes? body "## Test Results"))
          "Test Results section must be omitted entirely when there are no test artifacts")
      (is (not (str/includes? body "## Review"))
          "Review section must be omitted entirely when there are no review artifacts")
      (is (str/includes? body "## Summary"))
      (is (str/includes? body "## Files Changed")))))

(deftest ^{:stratum 0} render-pr-body-fallback-includes-sections-when-data-present-test
  (testing "Test Results and Review sections render when their data is present"
    (let [body (#'sut/render-pr-body-fallback
                {:release/pr-title "feat: Y" :release/pr-description "Added Y."}
                [{:code/files [{:path "src/y.clj" :action :create}]}]
                {:review-artifacts [{:review/decision :approved :review/summary "LGTM"}]
                 :test-artifacts   [{:test/results :passed :test/total 3 :test/passed 3}]})]
      (is (str/includes? body "## Test Results"))
      (is (str/includes? body "## Review"))
      (is (str/includes? body "LGTM")))))

(deftest ^{:stratum 0} render-pr-body-fallback-does-not-duplicate-summary-when-pr-description-already-structured-test
  (testing "when :release/pr-description already starts with ## Summary, fallback must not wrap it under another ## Summary"
    ;; The updated releaser prompt requires structured pr-description
    ;; with `## Summary / ## Why / ...`. The fallback must detect this
    ;; shape and use the description directly; wrapping under a second
    ;; `## Summary` would double-nest the heading and render badly on
    ;; GitHub. Without this guard the prompt fix and the renderer fix
    ;; interact pathologically.
    (let [structured "## Summary\n\n- Adds Y\n- Adds Z\n\n## Why\n\nBecause X.\n\n## Test plan\n\n- [x] ran tests"
          body       (#'sut/render-pr-body-fallback
                      {:release/pr-title "feat: Y" :release/pr-description structured}
                      [{:code/files [{:path "src/y.clj" :action :create}]}]
                      {})
          summary-count (count (re-seq #"(?m)^##\s+Summary\b" body))]
      (is (= 1 summary-count)
          "Exactly one `## Summary` heading — no double-nesting when pr-description is already structured")
      (is (str/includes? body "## Why")
          "The structured pr-description's own sections (e.g. `## Why`) must survive into the body verbatim"))))

(deftest ^{:stratum 0} render-pr-body-fallback-treats-blank-pr-description-as-absent-test
  (testing "an empty-string :release/pr-description falls back to pr-title for the Summary, not a blank Summary"
    (let [body (#'sut/render-pr-body-fallback
                {:release/pr-title "fix: only" :release/pr-description ""}
                [{:code/files [{:path "x" :action :modify}]}]
                {})]
      (is (str/includes? body "fix: only")
          "blank pr-description must be treated as absent — Summary falls back to pr-title"))))

(deftest ^{:stratum 0} render-pr-body-fallback-omits-section-when-formatter-returns-blank-test
  (testing "section is omitted when its formatted markdown is blank, even though artifacts exist"
    ;; format-review-decision / format-test-results return \"\" when artifacts
    ;; exist but lack their canonical fields. The empty string is truthy,
    ;; so a `(when (seq artifacts) ...)` guard alone would render an empty
    ;; `## Review` header. The non-blank-section helper guards against this.
    (let [body (#'sut/render-pr-body-fallback
                {:release/pr-title "x" :release/pr-description "x"}
                [{:code/files [{:path "p" :action :modify}]}]
                ;; Review/test artifacts present but with no usable fields:
                {:review-artifacts [{}]
                 :test-artifacts   [{}]})]
      (is (not (str/includes? body "## Test Results"))
          "Test Results omitted when the formatter has nothing to render")
      (is (not (str/includes? body "## Review"))
          "Review omitted when the formatter has nothing to render"))))

;; ============================================================================
;; pr-body-needs-update? — the policy guarding step-update-pr-body
;;
;; The 2026-05-19 regression overwrote good agent bodies with the docs file.
;; This predicate must say "needs update" only for genuinely degraded bodies.
(deftest ^{:stratum 0} pr-body-needs-update?-true-when-body-missing-test
  (is (true? (#'sut/pr-body-needs-update?
              {:release/pr-title "feat: X" :release/pr-body nil}))))

(deftest ^{:stratum 0} pr-body-needs-update?-true-when-body-blank-test
  (is (true? (#'sut/pr-body-needs-update?
              {:release/pr-title "feat: X" :release/pr-body "   \n  "}))))

(deftest ^{:stratum 0} pr-body-needs-update?-true-when-body-equals-title-test
  (testing "PR body that's just the title is degraded agent output — replace with structured fallback"
    (is (true? (#'sut/pr-body-needs-update?
                {:release/pr-title "feat: X" :release/pr-body "feat: X"})))))

(deftest ^{:stratum 0} pr-body-needs-update?-false-when-body-has-real-content-test
  (testing "a real PR body MUST NOT be overwritten — this is the regression pin"
    ;; The 2026-05-19 step-update-pr-body clobbered good agent bodies with
    ;; the docs-file content. The new policy: leave any non-degraded body alone.
    (is (false? (#'sut/pr-body-needs-update?
                 {:release/pr-title "feat: X"
                  :release/pr-body  "## Summary\n\n- did the thing\n- and the other thing\n\n## Why\n\nBecause Y."})))))

;------------------------------------------------------------------------------ Layer 1

;; ============================================================================
;; extract-code-artifacts
;; ============================================================================
(deftest ^{:stratum 1} extract-code-artifacts-from-artifact-type
  (testing "extracts content from :artifact/type :code"
    (let [artifacts [(make-code-artifact [{:path "a.clj" :action :create}])]
          result (sut/extract-code-artifacts artifacts)]
      (is (= 1 (count result)))
      (is (= [{:path "a.clj" :action :create}]
             (:code/files (first result)))))))

(deftest ^{:stratum 1} extract-code-artifacts-ignores-non-code
  (testing "non-code artifacts are excluded"
    (let [artifacts [{:artifact/type :review :artifact/content {:review/summary "ok"}}
                     {:artifact/type :test :artifact/content {:test/results :passed}}
                     (make-code-artifact [{:path "a.clj" :action :create}])]
          result (sut/extract-code-artifacts artifacts)]
      (is (= 1 (count result))))))

(deftest ^{:stratum 1} step-generate-metadata-uses-pre-provided-meta
  (testing "pre-provided release-meta is used as-is"
    (let [state {:release-meta test-release-meta}
          result (sut/step-generate-metadata state)]
      (is (= test-release-meta (:release-meta result))))))

;; ============================================================================
;; execute-release-phase — integration (short-circuit paths)
;; ============================================================================
(deftest ^{:stratum 1} execute-release-phase-missing-worktree-path
  (testing "fails when :worktree-path is absent"
    (let [workflow-state (make-workflow-state [])
          context {:executor :some-executor :environment-id "env-1" :create-pr? false}
          result (pipeline/execute-release-phase workflow-state context {})]
      (is (not (:success? result)))
      (is (= :missing-worktree-path (:type (first (:errors result))))))))

(deftest ^{:stratum 1} execute-release-phase-missing-executor
  (testing "fails when :executor is absent"
    (let [workflow-state (make-workflow-state [])
          context {:worktree-path "/tmp/wt" :environment-id "env-1" :create-pr? false}
          result (pipeline/execute-release-phase workflow-state context {})]
      (is (not (:success? result)))
      (is (= :missing-executor (:type (first (:errors result))))))))

(deftest ^{:stratum 1} execute-release-phase-missing-environment-id
  (testing "fails when :environment-id is absent"
    (let [workflow-state (make-workflow-state [])
          context {:worktree-path "/tmp/wt" :executor :some-executor :create-pr? false}
          result (pipeline/execute-release-phase workflow-state context {})]
      (is (not (:success? result)))
      (is (= :missing-environment-id (:type (first (:errors result))))))))

(deftest ^{:stratum 1} execute-release-phase-pre-provided-release-meta
  (testing "pre-provided release-meta skips metadata generation"
    ;; Fails at branch creation (mock executor returns exit 1), but metadata step passes
    (let [workflow-state (make-workflow-state [])
          exec (create-failing-mock-executor)
          context {:worktree-path "/tmp/wt" :executor exec
                   :environment-id "env-1" :create-pr? false}
          result (pipeline/execute-release-phase workflow-state context
                                                 {:release-meta test-release-meta})]
      ;; Error should NOT be metadata-related — pre-provided meta was used
      (is (not= :metadata-generation-failed (:type (first (:errors result))))))))

(deftest ^{:stratum 1} step-build-artifact-produces-artifact
  (testing "produces a release artifact from pipeline state"
    (let [state {:worktree-path "/tmp/wt"
                 :branch "mf/test"
                 :base-branch "main"
                 :commit-sha "abc123"
                 :create-pr? false
                 :release-meta test-release-meta
                 :write-metrics {:files-written 2 :total-operations 2}
                 :code-artifacts []}
          result (sut/step-build-artifact state)]
      (is (not (sut/failed? result)))
      (is (some? (:release-artifact result))))))

(deftest ^{:stratum 1} test-pr-body-lists-every-artifacts-files-once
  (testing "given an agent description and two code artifacts → the PR body has one ## Files Changed listing both artifacts' files"
    (let [body (#'sut/render-pr-body-fallback agent-release-meta two-code-artifacts {})]
      (is (= 1 (heading-count "Summary" body)))
      (is (= 1 (heading-count "Files Changed" body)))
      (is (str/includes? body "- `src/y.clj` (create)"))
      (is (str/includes? body "- `src/z.clj` (modify)")))))

(deftest ^{:stratum 1} test-pr-doc-keeps-the-agents-summary-once
  (testing "given an agent description that opens with ## Summary → the PR doc has one ## Summary, and one ## Files Changed listing both artifacts' files"
    (let [doc (#'sut/render-pr-doc-full agent-release-meta
                                        {:pr-number 42 :pr-url nil :branch "mf/feat-add-y"}
                                        two-code-artifacts
                                        {})]
      (is (= 1 (heading-count "Summary" doc)))
      (is (= 1 (heading-count "Files Changed" doc)))
      (is (str/includes? doc "## Why"))
      (is (str/includes? doc "- `src/y.clj` (create)"))
      (is (str/includes? doc "- `src/z.clj` (modify)")))))
