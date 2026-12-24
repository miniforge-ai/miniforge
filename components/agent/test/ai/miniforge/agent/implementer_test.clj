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
(ns ai.miniforge.agent.implementer-test
  "Tests for the Implementer agent."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.test :as test :refer [deftest testing is]]
   [clojure.string :as str]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.implementer.code :as impl-code]
   [ai.miniforge.agent.implementer.prompt :as impl-prompt]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.agent.submission-recovery :as submission-recovery]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.repo-index.interface :as messages]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

;; Test fixtures
(def ^{:stratum 0} valid-code-artifact
  {:code/id (random-uuid)
   :code/files [{:path "src/example/core.clj"
                 :content "(ns example.core)\n\n(defn hello [] \"world\")"
                 :action :create}]
   :code/dependencies-added []
   :code/tests-needed? true
   :code/language "clojure"
   :code/summary "Added example core"})

(def ^{:stratum 0} minimal-code-artifact
  {:code/id (random-uuid)
   :code/files [{:path "src/minimal.clj"
                 :content "(ns minimal)"
                 :action :create}]})

(def ^:private ^{:stratum 0} buffered-max-turns-cut-output
  "The result object Claude Code 2.1.339 writes, with `--output-format
   json`, for a run cut at `--max-turns 40`: the llm component's
   claude-buffered-output-test `cut-frame` capture, counted for 40 turns,
   without the fields the llm client does not read."
  (json/generate-string
   {:type "result" :subtype "error_max_turns" :is_error true
    :stop_reason "tool_use" :terminal_reason "max_turns" :num_turns 41
    :errors ["Reached maximum number of turns (40)"]
    :usage {:input_tokens 4000 :output_tokens 1000}}))

(defn- ^{:stratum 0} llm-response
  "Create a mock successful LLM response."
  [& {:keys [content tokens cost-usd tools-called]
      :or {content ""
           tokens 0
           cost-usd 0.0
           tools-called []}}]
  {:success true
   :content content
   :tokens tokens
   :cost-usd cost-usd
   :tools-called tools-called})

(defn- ^{:stratum 0} session-map
  "Create an artifact session map for tests."
  [& {:keys [pre-session-snapshot]
      :or {pre-session-snapshot {:untracked #{}
                                 :modified #{}
                                 :deleted #{}
                                 :added #{}}}}]
  {:dir "/tmp/miniforge-artifact-test"
   :mcp-config-path "/tmp/miniforge-artifact-test/mcp-config.json"
   :artifact-path "/tmp/miniforge-artifact-test/artifact.edn"
   :pre-session-snapshot pre-session-snapshot})

(defn- ^{:stratum 0} llm-error-response
  "Create a mock failed LLM response carrying `error`."
  [error]
  {:success false
   :error error})

(defn- ^{:stratum 0} created-file
  [path content]
  {:path path :content content :action :create})

(defn- ^{:stratum 0} collected-artifact
  "The artifact shape `file-artifacts/synthetic-artifact` builds from `files`."
  [files]
  {:code/files files
   :code/summary "files collected from agent working directory (no MCP submit)"
   :code/language "clojure"
   :code/tests-needed? true})

(defn- ^{:stratum 0} invoke-with-collected-files
  "Run `invoke-with-llm` in `session` with `chat-fn` as the LLM call.
   `written` is what the session-scoped collector returns (the files this
   session wrote); `task-change` is what the promoted collector returns
   (every file changed since the task base)."
  [session logger chat-fn written task-change]
  (with-redefs [artifact-session/create-session! (constantly session)
                artifact-session/write-mcp-config! identity
                artifact-session/read-artifact (constantly nil)
                artifact-session/read-context-misses (constantly nil)
                artifact-session/cleanup-session! (constantly nil)
                budget/resolve-cost-budget-usd (constantly 1.0)
                llm/chat chat-fn
                file-artifacts/collect-written-files (constantly written)
                file-artifacts/collect-worktree-files (constantly task-change)]
    (@#'implementer/invoke-with-llm
     nil "prompt" "system" {} {} nil logger [] {})))

(defn- ^{:stratum 0} find-log-entry
  "Find a specific event in collected log entries."
  [entries event]
  (some #(when (= event (:log/event %)) %) @entries))

;; Agent creation tests
(deftest ^{:stratum 0} create-implementer-test
  (testing "creates implementer with default config"
    (let [agent (implementer/create-implementer)]
      (is (some? agent))
      (is (= :implementer (:role agent)))
      (is (string? (:system-prompt agent)))
      (is (= {:tokens 100000 :cost-usd 5.0}
             (get-in agent [:config :budget])))))

  (testing "creates implementer with custom config"
    (let [agent (implementer/create-implementer {:config {:temperature 0.1}})]
      (is (= 0.1 (get-in agent [:config :temperature])))))

  (testing "creates implementer with logger"
    (let [[logger _] (log/collecting-logger)
          agent (implementer/create-implementer {:logger logger})]
      (is (some? (:logger agent))))))

;; Session checkpoint — iter-24 regression
(deftest ^{:stratum 0} session-checkpoint-is-stored-under-gitignored-directory
  (testing "the checkpoint lives under .miniforge/, not at the worktree root"
    ;; Iter-24 receipt: the old `.miniforge-session-id` path at the worktree
    ;; root was committed into git, so every fresh sub-workflow worktree
    ;; inherited a stale UUID. Passing `--resume <stale>` to Claude CLI
    ;; killed the session in ~5s with no output. Parent `.miniforge/` is
    ;; already gitignored in this repo, so moving the file there decouples
    ;; the runtime checkpoint from source control automatically.
    (let [write! @#'impl-session/write-session-checkpoint!
          read  @#'impl-session/read-session-checkpoint
          tmp   (java.io.File/createTempFile "mf-wt-" "")]
      (.delete tmp) (.mkdirs tmp)
      (try
        (let [wt (.getPath tmp)]
          (is (nil? (read wt))
              "a fresh worktree with no checkpoint reads nil")
          (write! wt "sess-123")
          (is (.exists (io/file wt ".miniforge" "session-id"))
              "the checkpoint MUST be written under .miniforge/ (gitignored)")
          (is (not (.exists (io/file wt ".miniforge-session-id")))
              "the legacy root path MUST NOT be used — it gets committed")
          (is (= "sess-123" (read wt))
              "round-trip: write then read returns the session id"))
        (finally
          (io/delete-file
            (io/file tmp ".miniforge" "session-id") true)
          (io/delete-file
            (io/file tmp ".miniforge") true)
          (.delete tmp))))))

(deftest ^{:stratum 0} read-session-checkpoint-tolerates-garbage
  (testing "blank content and read errors produce nil, not a bad --resume id"
    (let [write! @#'impl-session/write-session-checkpoint!
          read  @#'impl-session/read-session-checkpoint
          tmp   (java.io.File/createTempFile "mf-wt-" "")]
      (.delete tmp) (.mkdirs tmp)
      (try
        (write! (.getPath tmp) "   \n  ")
        (is (nil? (read (.getPath tmp)))
            "blank/whitespace content must read as nil — never fed to --resume")
        (finally
          (io/delete-file
            (io/file tmp ".miniforge" "session-id") true)
          (io/delete-file
            (io/file tmp ".miniforge") true)
          (.delete tmp))))))

(defn- ^{:stratum 0} recording-chat
  "An `llm/chat` stand-in that keeps its opts in `seen` and returns a
   session id."
  [seen]
  (fn [_client _prompt opts]
    (reset! seen opts)
    {:success true :session-id "s-new"}))

(deftest ^{:stratum 0} base-ref-candidates-avoid-ambiguous-branch-names
  (testing "bare branch names are not used as diff bases"
    (let [candidates (@#'impl-session/base-ref-candidates
                      {:execution/environment-metadata {:base-sha "abc123"
                                                        :base-branch "main"}})]
      (is (= ["abc123"
              "refs/remotes/origin/main"
              "origin/main"
              "refs/heads/main"]
             candidates))
      (is (not (contains? (set candidates) "main"))))))

(deftest ^{:stratum 0} base-ref-candidates-use-resume-merge-base-ranges
  (testing "resumed workspaces compare the original spec base to restored HEAD"
    (let [candidates (@#'impl-session/base-ref-candidates
                      {:execution/environment-metadata {:base-sha "task-sha"
                                                        :base-branch "task-restored"}
                       :execution/opts {:resume-workspace {:branch "task-restored"}}
                       :execution/input {:context {:git-commit "spec-sha"
                                                   :git-branch "dogfood/source"}}})]
      (is (= ["spec-sha...HEAD"
              "refs/remotes/origin/dogfood/source...HEAD"
              "origin/dogfood/source...HEAD"
              "refs/heads/dogfood/source...HEAD"
              "task-sha"
              "refs/remotes/origin/task-restored"
              "origin/task-restored"
              "refs/heads/task-restored"]
             candidates)))))

(deftest ^{:stratum 0} files-by-action-test
  (testing "groups files by action"
    (let [artifact {:code/files [{:path "a.clj" :content "" :action :create}
                                 {:path "b.clj" :content "" :action :modify}
                                 {:path "c.clj" :content "" :action :create}]}
          grouped (impl-code/files-by-action artifact)]
      (is (= 2 (count (:create grouped))))
      (is (= 1 (count (:modify grouped)))))))

(deftest ^{:stratum 0} total-lines-test
  (testing "counts total lines of code"
    (let [artifact {:code/files [{:path "a.clj"
                                  :content "line1\nline2\nline3"
                                  :action :create}
                                 {:path "b.clj"
                                  :content "line1\nline2"
                                  :action :modify}]}
          lines (impl-code/total-lines artifact)]
      (is (= 5 lines))))

  (testing "excludes deleted files from count"
    (let [artifact {:code/files [{:path "a.clj"
                                  :content "line1\nline2"
                                  :action :create}
                                 {:path "b.clj"
                                  :content "should not count"
                                  :action :delete}]}
          lines (impl-code/total-lines artifact)]
      (is (= 2 lines)))))

;; task->text tests
(deftest ^{:stratum 0} task->text-basic-test
  (testing "string task passes through"
    (is (= "hello" (impl-prompt/task->text "hello"))))

  (testing "map task uses :task/description"
    (is (= "Implement login"
           (impl-prompt/task->text {:task/description "Implement login"}))))

  (testing "includes plan when present"
    (let [text (impl-prompt/task->text {:task/description "Do thing"
                                        :task/plan "Step 1: foo\nStep 2: bar"})]
      (is (str/includes? text "Do thing"))
      (is (str/includes? text "## Plan"))
      (is (str/includes? text "Step 1: foo"))))

  (testing "includes intent when present"
    (let [text (impl-prompt/task->text {:task/description "Do thing"
                                        :task/intent {:scope ["src/core.clj"]}})]
      (is (str/includes? text "## Intent"))
      (is (str/includes? text "src/core.clj")))))

(deftest ^{:stratum 0} task->text-review-feedback-test
  (testing "includes review feedback as string"
    (let [text (impl-prompt/task->text {:task/description "Fix it"
                                        :task/review-feedback "Missing error handling in login"})]
      (is (str/includes? text "## Review Feedback (MUST FIX)"))
      (is (str/includes? text "Missing error handling in login"))))

  (testing "includes review feedback as map"
    (let [text (impl-prompt/task->text {:task/description "Fix it"
                                        :task/review-feedback {:issues ["no validation" "no tests"]}})]
      (is (str/includes? text "## Review Feedback (MUST FIX)"))
      (is (str/includes? text "no validation")))))

(deftest ^{:stratum 0} task->text-phase-handoff-test
  (testing "includes phase handoff before review feedback"
    (let [phase-handoff-header (str "## " (messages/t :prompt/phase-handoff-header))
          review-feedback-header (str "## " (messages/t :prompt/review-feedback-header))
          missing-group-summary "GROUP 3 missing"
          missing-group-id "GROUP 3"
          fallback-feedback "Fallback feedback"
          task-description "Fix it"
          handoff {:frame/kind :repair-request
                   :frame/body {:repair/findings
                                [{:finding/summary missing-group-summary
                                  :finding/group-id missing-group-id
                                  :finding/severity :blocking}]}}
          text (impl-prompt/task->text {:task/description task-description
                                        :task/phase-handoff handoff
                                        :task/review-feedback fallback-feedback})]
      (is (str/includes? text phase-handoff-header))
      (is (str/includes? text missing-group-summary))
      (is (str/includes? text (messages/t :prompt/phase-handoff-group-label)))
      (is (not (str/includes? text ":frame/kind")))
      (is (< (str/index-of text phase-handoff-header)
             (str/index-of text review-feedback-header))))))

(deftest ^{:stratum 0} task->text-verify-failures-test
  (testing "includes verify failures with test-results"
    (let [text (impl-prompt/task->text
                 {:task/description "Fix failing tests"
                  :task/verify-failures
                  {:test-results {:passed? false
                                  :test-count 5
                                  :fail-count 2
                                  :error-count 0}
                   :test-output "FAIL in (login-test)\nexpected: 200\n  actual: 401"}})]
      (is (str/includes? text "## Test Failures (MUST FIX)"))
      (is (str/includes? text "Test results:"))
      (is (str/includes? text ":fail-count 2"))
      (is (str/includes? text "FAIL in (login-test)"))
      (is (str/includes? text "expected: 200"))))

  (testing "includes verify failures without test-results"
    (let [text (impl-prompt/task->text
                 {:task/description "Fix it"
                  :task/verify-failures
                  {:error "Verification timed out"}})]
      (is (str/includes? text "## Test Failures (MUST FIX)"))
      (is (str/includes? text "Verify failure details:"))
      (is (str/includes? text "Verification timed out"))))

  (testing "includes both review feedback and verify failures"
    (let [text (impl-prompt/task->text
                 {:task/description "Fix everything"
                  :task/review-feedback "Add input validation"
                  :task/verify-failures
                  {:test-results {:passed? false :fail-count 1}}})]
      (is (str/includes? text "## Review Feedback (MUST FIX)"))
      (is (str/includes? text "Add input validation"))
      (is (str/includes? text "## Test Failures (MUST FIX)"))
      (is (str/includes? text ":fail-count 1"))))

  (testing "no verify section when verify-failures is nil"
    (let [text (impl-prompt/task->text {:task/description "Normal task"})]
      (is (not (str/includes? text "Test Failures"))))))

;; Repair tests
(deftest ^{:stratum 0} implementer-repair-test
  (testing "repairs missing ID"
    (let [agent (implementer/create-implementer)
          bad-artifact {:code/files [{:path "src/test.clj"
                                      :content "(ns test)"
                                      :action :create}]}
          result (core/repair agent bad-artifact {:code/id ["required"]} {})]
      (is (response/success? result))
      (is (uuid? (get-in result [:output :code/id])))))

  (testing "adds content to empty :create files"
    (let [agent (implementer/create-implementer)
          bad-artifact {:code/id (random-uuid)
                        :code/files [{:path "src/empty.clj"
                                      :content ""
                                      :action :create}]}
          result (core/repair agent bad-artifact {:files ["empty content"]} {})]
      (is (response/success? result))
      (is (seq (get-in result [:output :code/files 0 :content])))
      (is (:valid? (impl-code/validate-code-artifact (:output result)))))))

;; Full cycle tests
(deftest ^{:stratum 0} implementer-cycle-test
  (testing "full invoke-validate cycle fails without LLM (no silent fallback)"
    (let [agent (implementer/create-implementer)
          result (core/cycle-agent agent {} {:task/description "Create a helper function"
                                              :task/type :implement})]
      (is (= :error (:status result))))))

;; Tool-disallow-list — role-scoped restriction forcing the implementer onto
;; the MCP context cache (Fable #4 context side). Mirrors planner/tester.
(deftest ^{:stratum 0} implementer-disallowed-tools-contents-test
  (testing "names the native read/search tools (forced onto context_*)"
    (let [dt @#'impl-session/implementer-disallowed-tools]
      (doseq [t ["Read" "Grep" "Glob" "LS" "Agent"]]
        (is (some #{t} dt) (str "expected " t " in disallowed-tools")))))

  (testing "does NOT include the write tools — the implementer's whole job"
    (let [dt @#'impl-session/implementer-disallowed-tools]
      (doseq [t ["Write" "Edit" "MultiEdit"]]
        (is (nil? (some #{t} dt)) (str t " must stay allowed")))))

  (testing "does NOT include the MCP context tools"
    (let [dt @#'impl-session/implementer-disallowed-tools]
      (doseq [t ["context_read" "context_grep" "context_glob"]]
        (is (nil? (some #{t} dt)) (str "MCP tool " t " must NOT be disallowed")))))

  (testing "does NOT (yet) include Bash — kept for build/git; tighten if dogfood
            shows cat/rg-via-Bash cache evasion"
    (is (nil? (some #{"Bash"} @#'impl-session/implementer-disallowed-tools)))))

(deftest ^{:stratum 0} task->text-gate-failures-test
  (testing "a prior gate denial renders as an imperative repair section,
            one line per error, gate-tagged"
    (let [text (impl-prompt/task->text
                {:task/description "Rename the key"
                 :task/gate-failures
                 [{:gate :stale-references
                   :errors [{:message "':skipped' was removed by this change but is still referenced by: bb.edn"}
                            {:message "'read-ledger' was removed by this change but is still referenced by: tasks/report.clj"}]}]})]
      (is (str/includes? text "Gate denial"))
      (is (str/includes? text "[stale-references] ':skipped'"))
      (is (str/includes? text "tasks/report.clj"))
      (is (str/includes? text "DENIED by deterministic gates"))))
  (testing "absent gate failures render nothing"
    (is (not (str/includes?
              (impl-prompt/task->text {:task/description "x"})
              "Gate denial")))))

(deftest ^{:stratum 0} task->text-gate-failures-names-failing-tests-test
  (testing "a :tests-pass denial lists each failing test with its location"
    (let [text (impl-prompt/task->text
                {:task/description "Fix the ledger"
                 :task/gate-failures
                 [{:gate :tests-pass
                   :errors [{:type :tests-failed
                             :message "2 tests failed"
                             :failures [{:kind :fail
                                         :test "records-a-miss"
                                         :location "gap_wiring_test.clj:106"}
                                        {:kind :error
                                         :test "reads-the-ledger"}]}]}]})]
      (is (str/includes? text "[tests-pass] 2 tests failed"))
      (is (str/includes? text "- records-a-miss (gap_wiring_test.clj:106)"))
      (is (str/includes? text "- reads-the-ledger\n")
          "a failure without a location renders bare"))))

(deftest ^{:stratum 0} invoke-worktree-metadata-already-implemented-test
  (testing "worktree metadata artifact is canonical for already-implemented outcomes"
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          response {:success false
                    :content "Plan submitted but no final artifact text"
                    :tokens 7
                    :cost-usd 0.01
                    :error {:type "cli_error"
                            :message "artifact file not found"}}
          result (with-redefs [artifact-session/with-session
                               (fn [_context body-fn]
                                 {:llm-result (body-fn {})
                                  :artifact nil
                                  :worktree-artifacts {:implement {:status :already-implemented
                                                                   :summary "found in worktree metadata"}}
                                  :context-misses nil
                                  :pre-session-snapshot {:untracked #{}
                                                         :modified #{}
                                                         :deleted #{}
                                                         :added #{}}
                                  :session-mode :host})
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] response)
                               file-artifacts/collect-written-files
                               (fn [_ _] nil)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))]
      (is (= :already-implemented (:status result)))
      (is (= "found in worktree metadata" (:summary result)))
      (is (= [] (get-in result [:output :code/files]))))))

;------------------------------------------------------------------------------ Ceiling cut (2026-09-04 trap-bench series 9)
;;
;; Two implement turns hit the LLM client's :max-total ceiling mid-work.
;; The implementer promoted whatever was on disk (one file was a deps.edn
;; missing its :paths line), logged `:tokens 0 :tools-called []`, and the
;; phase reported success. A ceiling cut must be a failed result that
;; carries the timeout envelope, and the log must say what was cut.
(def ^{:stratum 0} ^:private min-implement-total-budget-ms
  "Floor for the implementer main-turn :max-total-ms — 30 minutes. Implement
   turns write many files and re-read context between writes; the 10-minute
   framework default cut two of them mid-work on 2026-09-04."
  1800000)

(defn- ^{:stratum 0} cut-response
  "LLM response shape `streaming-error-response` emits when the run hits
   the :max-total ceiling: timeout envelope + marker + the bookkeeping the
   client now carries for a cut run."
  []
  {:success false
   :error {:type "adaptive_timeout"
           :message "Adaptive timeout: Hard timeout: exceeded 600000ms limit (type: hard-limit, elapsed: 600042ms)"
           :timeout {:type :hard-limit :elapsed-ms 600042 :max-ms 600000}
           :stdout "Now let me write all the files"
           :exit-code -1}
   :anomaly {}
   :llm/terminated-by :max-total
   :tools-called ["mcp__context__context_read" "mcp__context__context_write"]
   :tool-call-count 2
   :tokens 8000
   :stop-reason "tool_use"})

(deftest ^{:stratum 0} recovery-cut-by-max-turns-keeps-its-answers-test
  (testing "the max-turns recovery sentinel carries the recovery turn's
            answers instead of dropping them with the failed artifact"
    (with-redefs [submission-recovery/run-recovery-session
                  (fn [& _] {:llm-result {:success true
                                          :content ""
                                          :tokens 50
                                          :num-turns 6
                                          :stop-reason "max_turns"}
                             :artifact nil
                             :worktree-artifacts {}
                             :codex-answers [{:peg-id "peg-a" :answer "yes"
                                              :timestamp "t1"}]
                             :session-mode :host
                             :pre-session-snapshot {:untracked #{} :modified #{}
                                                    :deleted #{} :added #{}}})
                  file-artifacts/collect-written-files (fn [_ _] nil)
                  file-artifacts/collect-worktree-files (fn [_ _] nil)]
      (let [[logger _] (log/collecting-logger {:min-level :trace})
            sentinel (@#'implementer/recover-implementer-submission
                      {:llm-client nil :config {} :context {}
                       :on-chunk nil :working-dir nil
                       :effective-system-prompt "s"
                       :input {} :normalized {:response {:success true}
                                              :content "prose"}
                       :logger logger})]
        (is (true? (get sentinel :ai.miniforge.agent.implementer/recovery-cut-by-max-turns?)))
        (is (= [{:peg-id "peg-a" :answer "yes" :timestamp "t1"}]
               (get sentinel :ai.miniforge.agent.implementer/recovery-codex-answers)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-session-in!
  "Run the implementer's session body in `session` with `working-dir`, the
   LLM call recorded in `seen`."
  [session working-dir seen]
  (with-redefs [budget/resolve-cost-budget-usd (constantly 1.0)
                llm/chat (recording-chat seen)]
    (impl-session/invoke-implementer-session session nil "p" "s" {} {} nil [] working-dir)))

(def ^:private ^{:stratum 1} max-turns-responses
  "The response a --max-turns cut reaches the implementer as, per Claude CLI
   version. The streamed exit-1 shape mirrors the llm client's
   `streaming-error-response`: no stderr, so the streamed text is the message.
   The buffered one is what a Claude client with no `on-chunk` returns for
   the result object Claude Code 2.1.339 writes on the cut."
  (let [agent-text "Next, run the tests."
        buffered-client (llm/create-client
                         {:backend :claude
                          :exec-fn (fn [& _] {:out buffered-max-turns-cut-output :err "" :exit 1})})]
    {"exit 0 (older Claude CLIs)"
     {:success true :stop-reason "max_turns" :num-turns 40 :tokens 5000
      :tools-called ["mcp__context__context_read"]}
     "exit 1 (current Claude CLIs)"
     {:success false :exit-code 1
      :error {:type "cli_error" :message agent-text :stdout agent-text}
      :stop-reason "max_turns" :num-turns 40 :tokens 5000
      :tools-called ["mcp__context__context_read"]}
     "exit 1, buffered call (current Claude CLIs)"
     (llm/chat buffered-client "prompt" {:max-turns 40})}))

;; Invoke tests
(deftest ^{:stratum 1} implementer-invoke-test
  (testing "fails explicitly without LLM backend (no silent fallback)"
    (let [agent (implementer/create-implementer)
          result (core/invoke agent
                              {:suggested-path "src/auth/login.clj"}
                              {:task/description "Implement user login"
                               :task/type :implement})]
      (is (= :error (:status result)))
      (is (some? (:error result)))))

  (testing "uses file artifact fallback when MCP artifact is missing"
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          fallback-artifact {:code/files [{:path "src/generated.clj"
                                           :content "(ns generated)"
                                           :action :create}]
                             :code/summary "Collected from working tree"
                             :code/language "clojure"
                             :code/tests-needed? true}
          response (llm-response :tokens 42 :cost-usd 0.12)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] response)
                               llm/success?
                               :success
                               llm/get-content
                               :content
                               file-artifacts/collect-written-files
                               (fn [_ _] fallback-artifact)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))
          fallback-log (find-log-entry entries :implementer/file-artifact-fallback)]
      (is (response/success? result))
      (is (= [{:path "src/generated.clj"
               :content "(ns generated)"
               :action :create}]
             (get-in result [:output :code/files])))
      (is (= "Collected from working tree"
             (get-in result [:output :code/summary])))
      (is (= :warn (:log/level fallback-log)))
      (is (= 1 (get-in fallback-log [:data :file-count])))))

  (testing "file artifact wins when LLM call failed (CLI timeout with files on disk)"
    ;; Iter 20 parity: Claude stalled after successful writes. The file-
    ;; artifact container-promotion must preempt the CLI-error branch
    ;; just like the planner's worktree-plan precedence.
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          fallback-artifact {:code/files [{:path "src/partial.clj"
                                           :content "(ns partial)"
                                           :action :create}]
                             :code/summary "written before stall"
                             :code/language "clojure"
                             :code/tests-needed? true}
          error-response {:success false
                          :error {:type "adaptive_timeout"
                                  :message "Adaptive timeout: stream-idle"
                                  :timeout {:type :stream-idle :elapsed-ms 180000}}
                          :anomaly {}}
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] error-response)
                               file-artifacts/collect-written-files
                               (fn [_ _] fallback-artifact)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))]
      (is (response/success? result)
          "file artifact container-promotion honors the work even on CLI error")
      (is (= [{:path "src/partial.clj"
               :content "(ns partial)"
               :action :create}]
             (get-in result [:output :code/files])))))

  (testing "a failed call that wrote nothing is not promoted with earlier rounds' files"
    ;; A refused redirect-round call; the task's tree still holds earlier rounds' files.
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          earlier-file (created-file "src/earlier_round.clj" "(ns earlier-round)")
          earlier-rounds (collected-artifact [earlier-file])
          refused (llm-error-response {:type "cli_error"
                                       :message "usage limit notice"
                                       :stdout "usage limit notice"})
          chat-calls (atom 0)
          refuse-call (fn [& _] (swap! chat-calls inc) refused)
          result (invoke-with-collected-files (session-map) logger refuse-call
                                              nil earlier-rounds)]
      (is (response/error? result))
      (is (true? (get-in result [:error :data :implementer/wrote-nothing?]))
          "the phase's curator must not promote the task's tree either")
      (is (nil? (get-in result [:output :code/files])))
      (is (= 2 @chat-calls) "the submission-recovery turn ran and was refused too")
      (is (nil? (find-log-entry entries :implementer/file-artifact-fallback)))))

  (testing "a failed call whose recovery turn throws keeps the exception's class"
    ;; The recovery turn stops before it finishes (an interrupt, a read
    ;; failure). The phase reads `:exception/class` as a cut turn, which
    ;; keeps its curator off the task's tree.
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          earlier-rounds (collected-artifact
                          [(created-file "src/earlier_round.clj" "(ns earlier-round)")])
          refused (llm-error-response {:type "cli_error"
                                       :message "usage limit notice"
                                       :stdout "usage limit notice"})
          chat-calls (atom 0)
          refuse-then-throw (fn [& _]
                              (if (= 1 (swap! chat-calls inc))
                                refused
                                (throw (ex-info "recovery interrupted" {}))))
          result (invoke-with-collected-files (session-map) logger refuse-then-throw
                                              nil earlier-rounds)]
      (is (response/error? result))
      (is (= 2 @chat-calls) "the submission-recovery turn ran and threw")
      (is (= "clojure.lang.ExceptionInfo" (get-in result [:error :data :exception/class]))
          "the phase's curator must not promote the task's tree")
      (is (nil? (get-in result [:output :code/files])))))

  (testing "a failed call that wrote files is promoted with the task's whole change"
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          earlier-file (created-file "src/earlier_round.clj" "(ns earlier-round)")
          this-file (created-file "src/this_round.clj" "(ns this-round)")
          written (collected-artifact [this-file])
          task-change (collected-artifact [earlier-file this-file])
          timed-out (llm-error-response {:type "adaptive_timeout"
                                         :message "Adaptive timeout: stream-idle"
                                         :timeout {:type :stream-idle}})
          result (invoke-with-collected-files (session-map) logger (constantly timed-out)
                                              written task-change)]
      (is (response/success? result))
      (is (= ["src/earlier_round.clj" "src/this_round.clj"]
             (mapv :path (get-in result [:output :code/files]))))))

  (testing "LLM error preserves :type + timeout shape in :data for diagnostics"
    ;; Iter 20 parity: the planner error path forwards llm-error as
    ;; :data. Same here so mf events show names the real failure
    ;; class instead of a bare message.
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          error-response {:success false
                          :error {:type "adaptive_timeout"
                                  :message "Adaptive timeout: stream-idle"
                                  :timeout {:type :stream-idle :elapsed-ms 180000}
                                  :exit-code -1}
                          :stop-reason "max_turns"
                          :num-turns 10}
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] error-response)
                               file-artifacts/collect-written-files
                               (fn [_ _] nil)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))]
      (is (response/error? result))
      (is (= "Adaptive timeout: stream-idle" (get-in result [:error :message])))
      (is (= "adaptive_timeout" (get-in result [:error :data :type])))
      (is (= :stream-idle (get-in result [:error :data :timeout :type])))
      (is (= "max_turns" (get-in result [:error :data :stop-reason])))
      (is (= 10 (get-in result [:error :data :num-turns])))))

  (testing "file artifact wins over a prose-only already-implemented claim"
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          fallback-artifact {:code/files [{:path "src/generated.clj"
                                           :content "(ns generated)"
                                           :action :create}]
                             :code/summary "Collected from working tree"
                             :code/language "clojure"
                             :code/tests-needed? true}
          response (llm-response :content "{:status :already-implemented :summary \"done\"}"
                                 :tokens 17
                                 :cost-usd 0.02)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] response)
                               llm/success?
                               :success
                               llm/get-content
                               :content
                               file-artifacts/collect-written-files
                               (fn [_ _] fallback-artifact)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))]
      (is (response/success? result))
      (is (= [{:path "src/generated.clj"
               :content "(ns generated)"
               :action :create}]
             (get-in result [:output :code/files])))))

  (testing "already-implemented fails closed on a repair attempt without artifact evidence"
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          response (llm-response :content "{:status :already-implemented :summary \"done\"}"
                                 :tokens 11
                                 :cost-usd 0.01)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] response)
                               llm/success?
                               :success
                               llm/get-content
                               :content
                               file-artifacts/collect-written-files
                               (fn [_ _] nil)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger []
                    {:task/review-feedback ["Fix the blocking issues"]}))
          rejected-log (find-log-entry entries :implementer/response-rejected)]
      (is (response/error? result))
      (is (= :implementer/unverified-already-implemented
             (get-in result [:error :data :code])))
      ;; Observability: the reject reason must surface as a structured
      ;; event so dogfood runs read WHY each iteration failed inline
      ;; instead of forcing a deep-dive trace read. Pin the new event
      ;; shape + the :reject/reason keyword the caller picks.
      (is (some? rejected-log)
          ":implementer/response-rejected event emitted on the
           unverified-already-implemented reject path")
      (is (= :unverified-already-implemented
             (get-in rejected-log [:data :reject/reason])))
      (is (true? (get-in rejected-log [:data :repair-attempt?])))))

  (testing "parseable already-implemented content survives an unsuccessful backend wrapper"
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          response {:success false
                    :content "{:status :already-implemented :summary \"done\"}"
                    :tokens 9
                    :cost-usd 0.01
                    :error {:type "cli_error"
                            :message "artifact file not found"}}
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] response)
                               file-artifacts/collect-written-files
                               (fn [_ _] nil)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                   nil "prompt" "system" {} {} nil logger [] {}))]
      (is (= :already-implemented (:status result)))
      (is (= "done" (:summary result)))
      (is (= [] (get-in result [:output :code/files]))))))

;; Validation tests
(deftest ^{:stratum 1} validate-code-artifact-test
  (testing "valid artifact passes validation"
    (let [result (impl-code/validate-code-artifact valid-code-artifact)]
      (is (:valid? result))
      (is (nil? (:errors result)))))

  (testing "minimal artifact passes validation"
    (let [result (impl-code/validate-code-artifact minimal-code-artifact)]
      (is (:valid? result))))

  (testing "missing required fields fails validation"
    (let [result (impl-code/validate-code-artifact {:code/files []})]
      (is (not (:valid? result)))))

  (testing "empty content for :create fails validation"
    (let [bad-artifact {:code/id (random-uuid)
                        :code/files [{:path "src/empty.clj"
                                      :content ""
                                      :action :create}]}
          result (impl-code/validate-code-artifact bad-artifact)]
      (is (not (:valid? result)))
      (is (contains? (:errors result) :files))))

  (testing "duplicate paths fail validation"
    (let [bad-artifact {:code/id (random-uuid)
                        :code/files [{:path "src/dup.clj"
                                      :content "(ns dup)"
                                      :action :create}
                                     {:path "src/dup.clj"
                                      :content "(ns dup2)"
                                      :action :modify}]}
          result (impl-code/validate-code-artifact bad-artifact)]
      (is (not (:valid? result))))))

;; Utility tests
(deftest ^{:stratum 1} code-summary-test
  (testing "returns code summary"
    (let [summary (impl-code/code-summary valid-code-artifact)]
      (is (uuid? (:id summary)))
      (is (number? (:file-count summary)))
      (is (map? (:actions summary)))
      (is (string? (:language summary)))
      (is (boolean? (:tests-needed? summary))))))

(deftest ^{:stratum 1} implementer-max-total-cut-is-a-failed-result-test
  (testing "a run cut by :max-total fails even with files on disk, and logs the cut"
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          partial-artifact {:code/files [{:path "components/codex-gap/deps.edn"
                                          :content "{:deps {}}"
                                          :action :create}
                                         {:path "src/partial.clj"
                                          :content "(ns partial)"
                                          :action :create}]
                            :code/summary "written before the cut"
                            :code/language "clojure"
                            :code/tests-needed? true}
          recovery-calls (atom 0)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] (cut-response))
                               submission-recovery/run-recovery-session
                               (fn [& _] (swap! recovery-calls inc) nil)
                               file-artifacts/collect-written-files
                               (fn [_ _] partial-artifact)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))
          cut-log (find-log-entry entries :implementer/llm-max-total-exceeded)
          called-log (find-log-entry entries :implementer/llm-called)]
      (is (response/error? result)
          "files on disk do not turn a ceiling cut into a success")
      (is (nil? (get-in result [:output :code/files])))
      (is (= :hard-limit (get-in result [:error :data :timeout :type]))
          "timeout envelope survives so the phase routes it as a backend timeout")
      (is (= :max-total (get-in result [:error :data :llm/terminated-by])))
      (is (= ["components/codex-gap/deps.edn" "src/partial.clj"]
             (get-in result [:error :data :partial-files])))
      (is (= 8000 (get-in result [:metrics :tokens]))
          "tokens the cut run consumed are reported")
      (is (= 0 @recovery-calls) "no submission-recovery turn after a ceiling cut")
      (is (nil? (find-log-entry entries :implementer/file-artifact-fallback))
          "no silent file-artifact promotion")
      (is (some? cut-log) "the cut is logged")
      (is (= :warn (:log/level cut-log)))
      (is (= 600042 (get-in cut-log [:data :elapsed-ms])))
      (is (= 600000 (get-in cut-log [:data :max-ms])))
      (is (= 2 (get-in cut-log [:data :tool-call-count])))
      (is (= 2 (get-in cut-log [:data :partial-file-count])))
      (is (= :max-total (get-in called-log [:data :terminated-by])))
      (is (false? (get-in called-log [:data :success])))
      (is (= 8000 (get-in called-log [:data :tokens])))
      (is (= ["mcp__context__context_read" "mcp__context__context_write"]
             (get-in called-log [:data :tools-called]))))))

(deftest ^{:stratum 1} implementer-max-total-cut-before-any-write-test
  (testing "a cut before the first write (nothing on disk) is still a failed result"
    ;; Iteration 5 of the 2026-09-04 run: ten context_read calls, cut
    ;; before any write. No file artifact at all — the partial-files
    ;; derivation and the cut log must handle a nil artifact.
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          recovery-calls (atom 0)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] (cut-response))
                               submission-recovery/run-recovery-session
                               (fn [& _] (swap! recovery-calls inc) nil)
                               file-artifacts/collect-written-files
                               (fn [_ _] nil)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))
          cut-log (find-log-entry entries :implementer/llm-max-total-exceeded)]
      (is (response/error? result))
      (is (= :hard-limit (get-in result [:error :data :timeout :type])))
      (is (= :max-total (get-in result [:error :data :llm/terminated-by])))
      (is (= :max-total (get-in result [:error :data :implementer/cut-by]))
          "the phase skips its curator for a cut turn")
      (is (= [] (get-in result [:error :data :partial-files])))
      (is (= 0 (get-in cut-log [:data :partial-file-count])))
      (is (= 0 @recovery-calls)))))

(defn- ^{:stratum 1} check-max-turns-cut-not-promoted
  [cli max-turns-response]
  (testing (str cli ": a max_turns cut does not promote partial files")
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          partial-artifact {:code/files [{:path "src/unfinished.clj"
                                          :content "(ns unfinished)"
                                          :action :create}]
                            :code/summary "written before turns ran out"
                            :code/language "clojure"
                            :code/tests-needed? true}
          recovery-calls (atom 0)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] max-turns-response)
                               submission-recovery/run-recovery-session
                               (fn [& _] (swap! recovery-calls inc) nil)
                               file-artifacts/collect-written-files
                               (fn [_ _] partial-artifact)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))
          cut-log (find-log-entry entries :implementer/llm-max-turns-exceeded)
          called-log (find-log-entry entries :implementer/llm-called)]
      (is (response/error? result)
          "files on disk must not be promoted when turns are exhausted")
      (is (nil? (get-in result [:output :code/files])))
      (is (= "max_turns" (get-in result [:error :data :stop-reason])))
      (is (= (:num-turns max-turns-response) (get-in result [:error :data :num-turns])))
      (is (= ["src/unfinished.clj"] (get-in result [:error :data :partial-files])))
      (is (= :max-turns (get-in result [:error :data :implementer/cut-by]))
          "the phase skips its curator for a cut turn")
      (is (= 0 @recovery-calls) "no submission-recovery turn after a max-turns cut")
      (is (nil? (find-log-entry entries :implementer/file-artifact-fallback))
          "no silent file-artifact promotion")
      (is (some? cut-log) "the max-turns cut is logged")
      (is (= :warn (:log/level cut-log)))
      (is (= (:num-turns max-turns-response) (get-in cut-log [:data :num-turns])))
      (is (= 1 (get-in cut-log [:data :partial-file-count])))
      (is (= (messages/t :error/llm-max-turns-exceeded)
             (get-in result [:error :message]))
          "the cut, not the agent's last text, is the error message")
      (is (= (:success max-turns-response) (get-in called-log [:data :success])))
      (is (= "max_turns" (get-in called-log [:data :stop-reason])))
      (is (= (:num-turns max-turns-response) (get-in called-log [:data :num-turns]))))))

(defn- ^{:stratum 1} check-recovery-max-turns-cut-not-promoted
  [cli max-turns-response]
  (testing (str cli ": recovery turn exhausting max_turns does not promote partial files")
    (let [[logger entries] (log/collecting-logger {:min-level :trace})
          recovery-partial {:code/files [{:path "src/recovery-partial.clj"
                                          :content "(ns recovery-partial)"
                                          :action :create}]
                            :code/summary "written during recovery before turns ran out"
                            :code/language "clojure"
                            :code/tests-needed? true}
          prose-response   {:success     true
                            :stop-reason "end_turn"
                            :num-turns   5
                            :tokens      1500
                            :content     "Here is my analysis of what needs to change."
                            :tools-called []}
          recovery-response (assoc max-turns-response
                                   :num-turns 6 :tokens 2000 :cost-usd 0.003)
          collect-calls    (atom 0)
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] prose-response)
                               submission-recovery/run-recovery-session
                               (fn [& _]
                                 {:llm-result        recovery-response
                                  :artifact           nil
                                  :worktree-artifacts nil
                                  :context-misses     nil
                                  :pre-session-snapshot nil
                                  :session-mode       :worktree})
                               file-artifacts/collect-written-files
                               (fn [_ _]
                                 ;; First call (primary session): no files written yet.
                                 ;; Second call (recovery collect-session-artifact): partial files.
                                 (when (> (swap! collect-calls inc) 1)
                                   recovery-partial))
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))
          cut-log (find-log-entry entries :implementer/llm-max-turns-exceeded)]
      (is (response/error? result)
          "partial files from a recovery-turn max-turns cut must not be promoted")
      (is (nil? (get-in result [:output :code/files])))
      (is (= "max_turns" (get-in result [:error :data :stop-reason])))
      (is (= 6 (get-in result [:error :data :num-turns])))
      (is (= ["src/recovery-partial.clj"] (get-in result [:error :data :partial-files])))
      (is (true? (get-in result [:error :data :recovery-turn?])))
      (is (= :max-turns (get-in result [:error :data :implementer/cut-by])))
      ;; Token/cost provenance: the error carries the RECOVERY turn's usage
      ;; (2000 tokens / $0.003) through error-response, plus the primary
      ;; turn's 1500 tokens: the recovery is a fresh session, and both
      ;; turns spent. The primary reported no cost, so the cost is a lower
      ;; bound.
      (is (= 3500 (get-in result [:metrics :tokens]))
          "both turns' tokens are in the error metrics")
      (is (= 0.003 (get-in result [:metrics :cost-usd]))
          "recovery turn cost-usd must be preserved in the error metrics")
      (is (true? (get-in result [:metrics :cost-unavailable?]))
          "the unpriced primary turn leaves the cost incomplete")
      (is (nil? (find-log-entry entries :implementer/file-artifact-fallback))
          "no silent file-artifact promotion")
      (is (some? cut-log) "the recovery max-turns cut is logged")
      (is (= :warn (:log/level cut-log)))
      (is (= 6 (get-in cut-log [:data :num-turns])))
      (is (= 1 (get-in cut-log [:data :partial-file-count])))
      (is (true? (get-in cut-log [:data :recovery-turn?]))))))

(deftest ^{:stratum 1} implementer-stream-idle-cut-keeps-file-promotion-test
  (testing "a stream-idle after successful writes still promotes the files (iter-20 precedence)"
    ;; Only :max-total refuses promotion: there the client cut a turn that
    ;; was still writing. Stream-idle means the model finished and hung,
    ;; so the work on disk is the work.
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          fallback-artifact {:code/files [{:path "src/done.clj"
                                           :content "(ns done)"
                                           :action :create}]
                             :code/summary "written before the hang"
                             :code/language "clojure"
                             :code/tests-needed? true}
          idle-response (-> (cut-response)
                            (assoc :llm/terminated-by :stream-idle)
                            (assoc-in [:error :timeout] {:type :stream-idle :elapsed-ms 420000}))
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               llm/chat
                               (fn [& _] idle-response)
                               file-artifacts/collect-written-files
                               (fn [_ _] fallback-artifact)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))]
      (is (response/success? result))
      (is (= [{:path "src/done.clj" :content "(ns done)" :action :create}]
             (get-in result [:output :code/files]))))))

(deftest ^{:stratum 1} implementer-progress-monitor-thresholds-loaded-test
  ;; Mirrors planner-progress-monitor-thresholds-loaded-test: guards the
  ;; implementer.edn ceiling at the LLM boundary so a prompt-loading
  ;; regression cannot silently drop the implementer back to the
  ;; 10-minute framework default.
  (testing ":progress-monitor passed to the LLM reflects implementer.edn's ceiling"
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          captured (atom nil)
          _ (with-redefs [artifact-session/create-session!
                          (fn [& _] (session-map))
                          artifact-session/write-mcp-config!
                          identity
                          artifact-session/read-artifact
                          (constantly nil)
                          artifact-session/read-context-misses
                          (constantly nil)
                          artifact-session/cleanup-session!
                          (constantly nil)
                          budget/resolve-cost-budget-usd
                          (fn [& _] 1.0)
                          llm/chat
                          (fn [_client _prompt opts]
                            (reset! captured opts)
                            (llm-response :content "" :tokens 1))
                          file-artifacts/collect-written-files
                          (fn [_ _] nil)
                          file-artifacts/collect-worktree-files
                          (fn [_ _] nil)]
              (@#'implementer/invoke-with-llm
               nil "prompt" "system" {} {} nil logger [] {}))
          monitor (:progress-monitor @captured)]
      (is (some? @captured) "LLM client should have been called")
      (is (some? monitor) ":progress-monitor opt must reach the LLM client")
      (is (>= (:max-total-ms @monitor) min-implement-total-budget-ms)
          "implement turns write many files; the ceiling must be ≥ 30 minutes"))))

(deftest ^{:stratum 1} recovery-answers-append-after-the-primary-log-test
  (testing "a recovery turn's answer_peg recordings merge AFTER the primary
            session's (SPEC §7.7.2 last-recording-wins includes recovery),
            and a recovery with answers but no promotable artifact loses
            neither the answers nor the error outcome"
    (let [[logger _] (log/collecting-logger {:min-level :trace})
          primary [{:peg-id "peg-a" :answer "no" :timestamp "t1"}]
          recovery [{:peg-id "peg-a" :answer "yes" :timestamp "t2"}]
          result (with-redefs [artifact-session/create-session!
                               (fn [& _] (session-map))
                               artifact-session/write-mcp-config!
                               identity
                               artifact-session/read-artifact
                               (constantly nil)
                               artifact-session/read-context-misses
                               (constantly nil)
                               artifact-session/read-context-reads
                               (constantly nil)
                               ;; Producer shape: read-codex-answers returns
                               ;; the §7.7.2 channel map, not a bare vector.
                               artifact-session/read-codex-answers
                               (constantly {:answers primary
                                            :answer-log :recorded})
                               artifact-session/cleanup-session!
                               (constantly nil)
                               budget/resolve-cost-budget-usd
                               (fn [& _] 1.0)
                               ;; clean success, prose only, no artifact ->
                               ;; submission-retry? fires
                               llm/chat
                               (fn [& _] {:success true
                                          :content "narrated the work, wrote nothing"
                                          :tokens 100
                                          :stop-reason "end_turn"})
                               ;; recovery turn: answers recorded, still no
                               ;; promotable artifact
                               submission-recovery/run-recovery-session
                               (fn [& _] {:llm-result {:success true
                                                       :content ""
                                                       :tokens 50
                                                       :stop-reason "end_turn"}
                                          :artifact nil
                                          :worktree-artifacts {}
                                          :codex-answers recovery
                                          :session-mode :host})
                               file-artifacts/collect-written-files
                               (fn [_ _] nil)
                               file-artifacts/collect-worktree-files
                               (fn [_ _] nil)]
                   (@#'implementer/invoke-with-llm
                    nil "prompt" "system" {} {} nil logger [] {}))]
      (is (= [{:peg-id "peg-a" :answer "no" :timestamp "t1"}
              {:peg-id "peg-a" :answer "yes" :timestamp "t2"}]
             (:codex-answers result))
          "primary first, recovery appended — last-recording-wins sees t2")
      (is (response/error? result)
          "answers-only recovery does not manufacture an artifact success"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-only-a-host-session-uses-the-session-checkpoint
  (let [write! @#'impl-session/write-session-checkpoint!
        read   @#'impl-session/read-session-checkpoint
        tmp    (java.io.File/createTempFile "mf-wt-" "")
        seen   (atom nil)]
    (.delete tmp) (.mkdirs tmp)
    (try
      (write! (.getPath tmp) "s-host")
      (testing "given a capsule session → the host worktree's checkpoint is neither read nor written"
        (run-session-in! {:capsule? true} (.getPath tmp) seen)
        (is (not (contains? @seen :resume)))
        (is (= "s-host" (read (.getPath tmp)))))
      (testing "given a host session → it resumes the checkpoint and records the new id"
        (run-session-in! {} (.getPath tmp) seen)
        (is (= "s-host" (:resume @seen)))
        (is (= "s-new" (read (.getPath tmp)))))
      (finally
        (io/delete-file (io/file tmp ".miniforge" "session-id") true)
        (io/delete-file (io/file tmp ".miniforge") true)
        (.delete tmp)))))

(deftest ^{:stratum 2} implementer-max-turns-cut-is-a-failed-result-test
  (doseq [[cli max-turns-response] max-turns-responses]
    (check-max-turns-cut-not-promoted cli max-turns-response)))

(deftest ^{:stratum 2} implementer-recovery-max-turns-cut-is-a-failed-result-test
  ;; The primary turn's cut-by-max-turns? does not cover the submission-
  ;; recovery turn, a separate session with its own --max-turns budget.
  (doseq [[cli max-turns-response] max-turns-responses]
    (check-recovery-max-turns-cut-not-promoted cli max-turns-response)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (test/run-tests 'ai.miniforge.agent.implementer-test)

  :leave-this-here)
