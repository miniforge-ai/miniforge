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
(ns ai.miniforge.agent.reviewer-test
  "Tests for the reviewer agent."
  (:require
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.reviewer :as reviewer]
   [ai.miniforge.agent.reviewer.artifact :as r-artifact]
   [ai.miniforge.agent.reviewer.combine :as r-combine]
   [ai.miniforge.agent.reviewer.prompts :as reviewer-prompts]
   [ai.miniforge.agent.reviewer.session :as r-session]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.loop.interface :as loop]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Regression-floor constants
(def ^{:stratum 0} ^:private min-total-budget-ms
  "Floor for the reviewer's :max-total-ms, which bounds one review pass.
   Below this, long but legitimate reviews are killed mid-turn: one
   turn at the 32,000-token output cap takes about 540s, and a review
   that reaches the cap needs a second turn."
  1200000)

(def ^{:stratum 0} ^:private unparseable-output-token-count
  42)

(def ^{:stratum 0} ^:private parseable-backend-failure-token-count
  7)

(def ^{:stratum 0} ^:private timeout-review-token-count
  9)

(def ^{:stratum 0} ^:private timeout-success-wrapper-token-count
  11)

(def ^{:stratum 0} ^:private backend-timeout-elapsed-ms
  120183)

(def ^{:stratum 0} ^:private wrapped-timeout-elapsed-ms
  120228)

(def ^{:stratum 0} ^:private hard-limit-max-total-ms
  1200000)

(def ^{:stratum 0} ^:private hard-limit-elapsed-ms
  1200412)

(def ^{:stratum 0} ^:private backend-timeout-stop-reason
  "timeout")

(def ^{:stratum 0} ^:private backend-timeout-num-turns
  4)

(def ^{:stratum 0} ^:private backend-timeout-type
  "adaptive_timeout")

(def ^{:stratum 0} ^:private test-t
  (messages/create-translator "config/agent/test-fixtures/en-US.edn"
                              :agent-reviewer-test/fixtures))

;------------------------------------------------------------------------------ Test fixtures
(defn ^{:stratum 0} passing-gate
  "Create a gate that always passes."
  [gate-id]
  (loop/custom-gate gate-id :test
                    (fn [_artifact _context]
                      (loop/pass-result gate-id :test))))

(defn ^{:stratum 0} failing-gate
  "Create a gate that always fails with non-blocking errors."
  [gate-id error-message]
  (loop/custom-gate gate-id :test
                    (fn [_artifact _context]
                      (loop/fail-result gate-id :test
                                        [(assoc (loop/make-error :test-error error-message)
                                                :severity :non-blocking)]))))

(defn ^{:stratum 0} warning-gate
  "Create a gate that passes but emits warnings."
  [gate-id warning-message]
  (loop/custom-gate gate-id :test
                    (fn [_artifact _context]
                      (loop/pass-result gate-id :test
                                        :warnings [(loop/make-error :warning warning-message)]))))

(def ^{:stratum 0} sample-artifact
  ;; `:task/scope` carries the broad fixture scope so the reviewer's
  ;; required-scope contract (PR #1039) doesn't trip tests that aren't
  ;; about scope per se. Scope-specific tests below override or remove
  ;; this when they need to exercise scope behavior explicitly.
  {:artifact/id (random-uuid)
   :artifact/type :code
   :artifact/content {:code/files [{:path "src/example.clj"
                                    :content "(ns example)\n(defn hello [] \"world\")"
                                    :action :create}]}
   :task/scope ["src" "components" "bases"]})

(defn- ^{:stratum 0} review-gate-feedback
  ([] (review-gate-feedback :unknown 0))
  ([gate-id duration-ms]
   {:gate-id gate-id
    :gate-type :unknown
    :passed? true
    :errors []
    :warnings []
    :duration-ms duration-ms}))

(deftest ^{:stratum 0} split-review-failure-normalizes-response-map-test
  (testing "aggregate tokens are added to a valid failed response map"
    (let [combined (r-combine/combine-normalized-review-results
                    [{:parsed-content nil
                      :content "failed"
                      :tokens 3
                      :response {:success false :error :timeout}}])]
      (is (= {:success false :error :timeout :tokens 3}
             (:response combined)))))
  (testing "absent and malformed failed responses become maps"
    (doseq [response [nil false :not-a-map 42 []]
            :let [combined (r-combine/combine-normalized-review-results
                            [{:parsed-content nil
                              :content "failed"
                              :tokens 3
                              :response response}])]]
      (is (= {:tokens 3} (:response combined))
          (str "normalized " (pr-str response))))))

(deftest ^{:stratum 0} split-review-failure-keeps-every-split-usage-marker-test
  (testing "a later split refused: the failed result keeps the markers of earlier, parsed splits; the refused split spent nothing and marks nothing"
    (let [refused {:parsed-content nil :content "" :tokens 0 :cost-usd nil
                   :usage-unavailable? false :cost-unavailable? false
                   :response {:success false :error {:type "session-files-refused" :message "refused"}}}
          split (fn [extra] (merge {:parsed-content {:review/decision :approved} :content "review" :tokens 5
                                    :cost-usd 0.05M :usage-unavailable? false :cost-unavailable? false}
                                   extra))
          combined #(r-combine/combine-normalized-review-results [(split {}) (split %) refused])]
      (doseq [[extra usage? cost? why]
              [[{:tokens 0 :usage-unavailable? true :cost-usd 0.02M} true false "usage unreported, its cost reported"]
               [{:cost-usd 0.01M :cost-unavailable? true} false true "only part of its cost reported"]
               [{:tokens 0 :usage-unavailable? true :cost-usd nil} true true "neither usage nor cost reported"]
               [{:tokens 40 :cost-usd nil} false true "exact usage reported, no cost"]
               [{} false false "every split that spent tokens reported its cost"]
               [{:tokens nil :cost-usd nil} false false "no token count, as a response with :tokens nil gives, and no cost"]]
              :let [result (combined extra)]]
        (is (= "session-files-refused" (get-in result [:response :error :type])) why)
        (is (= usage? (:usage-unavailable? result)) why)
        (is (= cost? (:cost-unavailable? result)) why)))))

(deftest ^{:stratum 0} split-review-success-keeps-every-split-usage-marker-test
  (testing "every split parsed: the merged review holds the splits' tokens, cost and markers"
    (let [split (fn [extra] (merge {:parsed-content {:review/decision :approved} :content "review" :tokens 5
                                    :cost-usd 0.05M :usage-unavailable? false :cost-unavailable? false}
                                   extra))
          spend #(select-keys (r-combine/combine-normalized-review-results [(split {}) (split %)])
                              [:tokens :cost-usd :usage-unavailable? :cost-unavailable?])]
      (is (= {:tokens 10 :cost-usd 0.10M :usage-unavailable? false :cost-unavailable? false} (spend {})))
      (is (= {:tokens 5 :cost-usd 0.05M :usage-unavailable? true :cost-unavailable? true}
             (spend {:tokens 0 :cost-usd nil :usage-unavailable? true}))))))

(deftest ^{:stratum 0} split-review-keeps-each-session-blocker-string-test
  (testing "every split parsed: the merged review holds the blocker strings each session named"
    (let [split (fn [review] {:parsed-content review :content "review" :tokens 1})
          combined (r-combine/combine-normalized-review-results
                    [(split {:review/decision :rejected :review/blocking-issues ["real blocker"]})
                     (split {:review/decision :approved})])]
      (is (= ["real blocker"] (get-in combined [:parsed-content :review/blocking-issues]))))))

(deftest ^{:stratum 0} split-review-records-each-session-decision-test
  (testing "every split parsed: the merged result holds each session's own decision"
    (let [split (fn [review] {:parsed-content review :content "review" :tokens 1})
          combined (r-combine/combine-normalized-review-results
                    [(split {:review/decision :changes-requested})
                     (split {})])]
      (is (= :changes-requested (get-in combined [:parsed-content :review/decision])))
      (is (= [:changes-requested nil] (:session-decisions combined))))))

(deftest ^{:stratum 0} split-session-answer-channel-merges-test
  ;; §7.7.2: split reviewer sessions each have their own answers.edn;
  ;; the run's durable record is their in-session-order concatenation,
  ;; and any torn per-session log wins the merged marker — a partially
  ;; lost record must not read as a complete one.
  (let [invoke-split!
        (fn [channels]
          (let [remaining (atom channels)]
            (with-redefs [artifact-session/with-readonly-session
                          (fn [_context _body-fn]
                            (let [ch (first @remaining)]
                              (swap! remaining rest)
                              (assoc ch :llm-result {:success true :content ""})))
                          llm/success? (constantly true)
                          llm/get-content (constantly "")]
              (#'reviewer/invoke-reviewer-sessions
               {} ::client "prompt" nil ["system-a" "system-b"] nil 1.0 10))))]
    (testing "answers concatenate in session order"
      (let [normalized (invoke-split!
                        [{:codex-answers [{:peg-id "p" :answer "no" :timestamp "t1"}]
                          :codex-answer-log :recorded}
                         {:codex-answers [{:peg-id "p" :answer "yes" :timestamp "t2"}]
                          :codex-answer-log :recorded}])]
        (is (= [{:peg-id "p" :answer "no" :timestamp "t1"}
                {:peg-id "p" :answer "yes" :timestamp "t2"}]
               (:codex-answers normalized))
            "session order preserved — last-recording-wins stays meaningful")
        (is (= :recorded (:codex-answer-log normalized)))))
    (testing "a torn per-session log wins the merged marker"
      (let [normalized (invoke-split!
                        [{:codex-answers [{:peg-id "p" :answer "no" :timestamp "t1"}]
                          :codex-answer-log :recorded}
                         {:codex-answers nil :codex-answer-log :unreadable}])]
        (is (= [{:peg-id "p" :answer "no" :timestamp "t1"}]
               (:codex-answers normalized))
            "the readable session's answers survive")
        (is (= :unreadable (:codex-answer-log normalized))
            "LOST observations in either split must not read as a clean record")))))

(defn- ^{:stratum 0} adaptive-timeout-message
  [elapsed-ms]
  (str "Adaptive timeout: No stream output for "
       elapsed-ms
       "ms"))

(defn- ^{:stratum 0} mock-llm-response
  [content & {:as extra}]
  (merge {:success? true
          :content content
          :tokens 1}
         extra))

(defn- ^{:stratum 0} counting-readonly-session
  "A stand-in for `with-readonly-session` that counts the sessions opened
   and runs each body with no session files."
  [sessions]
  (fn [_context body-fn]
    (swap! sessions inc)
    {:llm-result (body-fn {})}))

(defn- ^{:stratum 0} answering-readonly-session
  "A stand-in for `with-readonly-session`: each session it opens returns
   the next map of `channels`, its §7.7.2 answer keys, with the body's
   result as `:llm-result`."
  [channels]
  (let [remaining (atom channels)]
    (fn [_context body-fn]
      (assoc (ffirst (swap-vals! remaining rest)) :llm-result (body-fn {})))))

(deftest ^{:stratum 0} test-reviewer-rejects-degraded-implement-handoff
  (testing "default reviewer rejects curated artifacts marked as degraded handoffs"
    (let [reviewer (reviewer/create-reviewer {:llm-backend nil})
          artifact {:code/id (random-uuid)
                    :code/files [{:path "src/example.clj"
                                  :content "(ns example)"
                                  :action :create}]
                    :code/degraded-handoff? true
                    :code/scope-deviations []}
          result (core/invoke reviewer {} artifact)
          review (:artifact result)]
      (is (= :rejected (:review/decision review)))
      (is (seq (:review/blocking-issues review))))))

(deftest ^{:stratum 0} test-reviewer-rejects-scope-deviations
  (testing "default reviewer rejects artifacts with curator-reported scope deviations"
    (let [reviewer (reviewer/create-reviewer {:llm-backend nil})
          artifact {:code/id (random-uuid)
                    :code/files [{:path "docs/out-of-scope.md"
                                  :content "oops"
                                  :action :modify}]
                    :code/scope-deviations ["docs/out-of-scope.md"]}
          result (core/invoke reviewer {} artifact)
          review (:artifact result)]
      (is (= :rejected (:review/decision review)))
      (is (some #(re-find #"out-of-scope" %) (:review/blocking-issues review))))))

;; Enumeration-retry validator, well-formed-recovery?, recover-review-
;; enumeration tests moved to reviewer/llm_response_test.clj (PR-F).
;; normalize-llm-decision tests moved to reviewer/issues_test.clj (PR-C).
;------------------------------------------------------------------------------ Scope-boundary tests
;; The reviewer prompt and helper resolve a per-task scope so adjacent-file
;; findings can't drive the verdict on tightly-scoped refactors. The 2026-06-04
;; eliminate-requiring-resolve dogfood failed 20/20 tasks because the reviewer
;; held every diff to the FULL standards bar across all changed files.
;;
;; Pure-helper coverage moved to `ai.miniforge.agent.reviewer.scope-test`
;; (PR #1039 decomposition). Kept here: the reviewer-side wiring tests —
;; prompt rendering and the end-to-end `core/invoke` integration.
;; build-review-prompt + format-artifact-for-review tests moved to
;; reviewer/prompts_test.clj (PR-E).
;; sanitize-review-issues tests moved to reviewer/issues_test.clj (PR-C).
(def ^{:stratum 0} ^:private scope-test-review-content
  ;; Two blocking findings: one in scope (components/foo/src/a.clj), one
  ;; adjacent-file noise (components/baz/src/b.clj). With the post-LLM
  ;; filter active, only the in-scope finding should drive the verdict;
  ;; the adjacent one should land in :review/out-of-scope-observations.
  (str "```clojure\n"
       "{:review/decision :changes-requested\n"
       " :review/issues [{:severity :blocking\n"
       "                  :file \"components/foo/src/a.clj\"\n"
       "                  :description \"in-scope blocker\"}\n"
       "                 {:severity :blocking\n"
       "                  :file \"components/baz/src/b.clj\"\n"
       "                  :description \"adjacent-file blocker\"}]\n"
       " :review/summary \"mixed\"}\n"
       "```"))

;; Linux dogfood run 32: a DAG task planned to change one file also moved a
;; vector into two others, and review approved a blocking defect in one of
;; them as an out-of-scope observation.
(def ^{:stratum 0} ^:private planned-file
  "components/agent/src/ai/miniforge/agent/artifact_session/cli_config.clj")

(def ^{:stratum 0} ^:private unplanned-file
  "components/agent/resources/config/agent/tool-policy.edn")

(def ^{:stratum 0} ^:private untouched-file
  "components/agent/src/ai/miniforge/agent/tool_supervisor.clj")

(defn- ^{:stratum 0} blocking-issue [file description]
  {:severity :blocking :file file :description description})

(defn- ^{:stratum 0} review-content
  "The LLM's reply carrying `review` as the reviewer prompt asks for it."
  [review]
  (str "```clojure\n" (pr-str review) "\n```"))

(defn- ^{:stratum 0} dag-review-input
  "Review input as `build-review-task` builds it for a DAG task: the plan's
   files at `:task/files-in-scope`, the curated artifact at `:task/artifact`."
  [planned written]
  (let [files (mapv (fn [path] {:path path :content "" :action :modify}) written)]
    {:task/title          "T"
     :task/files-in-scope planned
     :task/artifact       {:code/files files}}))

(def ^{:stratum 0} ^:private ledger-path
  "The one source file the spec-level reviews below review."
  "src/ledger.clj")

(def ^{:stratum 0} ^:private audit-path
  "A source file the spec-level change below left alone."
  "src/audit.clj")

(def ^{:stratum 0} ^:private unevidenced-approval
  "A spec-level approval that cites no evidence."
  (pr-str {:review/decision :approved :review/issues []}))

(def ^{:stratum 0} ^:private warnings-only-rejection
  "A spec-level rejection whose only issue is a warning, citing no evidence."
  (pr-str {:review/decision :changes-requested
           :review/issues [{:severity :warning :description "no retention check"}]}))

(defn- ^{:stratum 0} merged-review [& contents]
  (pr-str (apply merge (map edn/read-string contents))))

(def ^{:stratum 0} ^:private ledger-blocker
  "The blocker a spec-level rejection names in `ledger-path`."
  "entries are not logged")

;; Tool-disallow-list — the reviewer is forced onto the MCP context cache and
;; blocked from all mutation (Fable #4 context side, reviewer rewire).
(deftest ^{:stratum 0} reviewer-disallowed-tools-contents-test
  (testing "names the native read/search tools (forced onto context_*)"
    (let [dt @#'r-session/reviewer-disallowed-tools]
      (doseq [t ["Read" "Grep" "Glob" "LS" "Agent"]]
        (is (some #{t} dt) (str "expected " t " in disallowed-tools")))))

  (testing "blocks ALL mutation — the reviewer inspects, never writes"
    (let [dt @#'r-session/reviewer-disallowed-tools]
      (doseq [t ["Write" "Edit" "MultiEdit" "Bash"]]
        (is (some #{t} dt) (str t " must be disallowed for a read-only reviewer")))))

  (testing "is exactly the native tool set — the MCP read tools are allowlisted
            by their prefixed wire names (e.g. mcp__context__context_read) and
            are never in this native disallow-list, so reads route through the
            cache. Pinned so any change is deliberate."
    (is (= #{"Read" "Grep" "Glob" "LS" "Agent" "Bash" "Write" "Edit" "MultiEdit"}
           (set @#'r-session/reviewer-disallowed-tools)))))

;------------------------------------------------------------------------------ Context-budget shedding (N12 §5)
(def ^{:stratum 0} ^:private assemble-review-within-budget #'reviewer/assemble-review-within-budget)

(defn- ^{:stratum 0} code-artifact
  "n files, each `chars` bytes of body — the inlined contributor the reviewer
   sheds when the prompt would overflow."
  [n chars]
  {:code/files (vec (for [i (range n)]
                      {:path (str "src/f" i ".clj")
                       :action :modify
                       :content (apply str (repeat chars \x))}))})

(defn- ^{:stratum 0} review-input [artifact]
  {:task/title "T" :task/scope ["src"] :task/artifact artifact})

(deftest ^{:stratum 0} test-reviewer-split-session-summary-fallback
  (testing "split reviews without per-session summaries still produce a useful summary"
    (let [combine #'r-combine/combine-parsed-reviews
          result (combine [{:review/decision :approved
                            :review/issues []}
                           {:review/decision :changes-requested
                            :review/issues []}])]
      (is (= :changes-requested (:review/decision result)))
      (is (= "Split reviewer sessions completed."
             (:review/summary result))))))

(deftest ^{:stratum 0} split-reviews-keep-every-sessions-evidence-test
  (let [combine #'r-combine/combine-parsed-reviews
        entry   (fn [n] {:criterion n :met? true :kind :file :file "README.md"})]
    (testing "given sessions that cite evidence → every entry, in session order"
      (is (= [(entry 1) (entry 2)]
             (:review/criteria-evidence
              (combine [{:review/decision :approved :review/criteria-evidence [(entry 1)]}
                        {:review/decision :approved :review/criteria-evidence [(entry 2)]}])))))
    (testing "given none, or a value that is not a list → no such key"
      (is (not (contains? (combine [{:review/decision :approved}
                                    {:review/decision :approved
                                     :review/criteria-evidence (entry 1)}])
                          :review/criteria-evidence))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private spec-review-input
  "Review input as `build-review-task` builds it for the review of a spec's whole
   change: the spec's criterion, with evidence asked for, and a one-file change."
  {:task/title               "T"
   :task/scope               ["src"]
   :task/acceptance-criteria ["Entries are logged"]
   :task/criteria-evidence?  true
   :task/artifact            {:code/files [{:path ledger-path :action :modify
                                            :content "(ns ledger)\n\n(defn save [log entry]\n  (log/append! log entry))\n"}]}})

(def ^{:stratum 1} ^:private evidenced-approval
  "A spec-level approval citing evidence that holds for its one criterion."
  (pr-str {:review/decision :approved
           :review/issues []
           :review/criteria-evidence [{:criterion 1 :met? true :kind :behavior
                                       :file ledger-path
                                       :quote "(log/append! log entry)"
                                       :name "append!"}]}))

(def ^{:stratum 1} ^:private ledger-rejection
  "A spec-level rejection naming `ledger-blocker` as a blocking issue."
  (pr-str {:review/decision :changes-requested
           :review/issues [{:severity :blocking :file ledger-path :description ledger-blocker}]}))

(defn- ^{:stratum 1} scripted-chat
  "A stand-in for `llm/chat` that records each call's options in `calls`
   and answers each call with the next of `outputs`."
  [calls outputs]
  (let [remaining (atom outputs)]
    (fn [_client _prompt opts]
      (swap! calls conj opts)
      (mock-llm-response (ffirst (swap-vals! remaining rest))))))

(defn- ^{:stratum 1} invoke-reviewer-with-session-answers
  "The result of a gate-less reviewer on `sample-artifact` whose LLM calls
   go to `chat` and whose read-only sessions record `channels` in order,
   one per session."
  [chat channels]
  (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                artifact-session/with-readonly-session (answering-readonly-session channels)
                llm/chat chat
                llm/success? :success?
                llm/get-content :content]
    (core/invoke (reviewer/create-reviewer {:llm-backend ::mock-backend :gates []})
                 {} sample-artifact)))

(defn- ^{:stratum 1} approval-listing-a-blocker
  "The LLM's reply giving `decision` beside one :blocking issue on `file`."
  [decision file description]
  (review-content {:review/decision decision
                   :review/issues   [(blocking-issue file description)]}))

(def ^{:stratum 1} ^:private unplanned-write-review
  {:review/decision :changes-requested
   :review/issues   [(blocking-issue unplanned-file "unplanned-write blocker")
                     (blocking-issue untouched-file "untouched-file blocker")]
   :review/summary  "mixed"})

(def ^{:stratum 1} ^:private valid-review-blocking-description
  (test-t :reviewer-test/valid-review-blocking-description))

(def ^{:stratum 1} ^:private valid-review-content
  (test-t :reviewer-test/valid-review-content))

(defn- ^{:stratum 1} wrapped-timeout-message
  [elapsed-ms]
  (str (adaptive-timeout-message elapsed-ms)
       " (type: stream-idle, elapsed: "
       elapsed-ms
       "ms)"))

(defn- ^{:stratum 1} timeout-only-review-content
  ([blocking-message]
   (timeout-only-review-content blocking-message [(review-gate-feedback)]))
  ([blocking-message gate-results]
   (pr-str {:review/decision :rejected
            :review/gate-results gate-results
            :review/blocking-issues [blocking-message]
            :review/recommendations []})))

(defn- ^{:stratum 1} backend-timeout-error
  ([message]
   (backend-timeout-error message nil))
  ([message data]
   (cond-> {:type backend-timeout-type
            :message message}
     data (assoc :data data))))

(defn- ^{:stratum 1} stream-idle-llm-error
  "Build the LLM-error shape `streaming-error-response` produces when the
   stream-idle adaptive timeout fires — the same shape `llm/get-error`
   surfaces. The 2026-06-05 dogfood (`adhoc-944448986`) hit exactly
   this path on the reviewer LLM call."
  [elapsed-ms]
  (let [message (str "Adaptive timeout: No stream output for " elapsed-ms
                     "ms (type: stream-idle, elapsed: " elapsed-ms "ms)")]
    {:type backend-timeout-type
     :message message
     :timeout {:type :stream-idle
               :message (str "No stream output for " elapsed-ms "ms")
               :elapsed-ms elapsed-ms
               :stats {:lines-read 0}}}))

(defn- ^{:stratum 1} hard-limit-llm-error
  "Build the LLM-error shape `streaming-error-response` produces when the
   progress monitor's HARD-LIMIT adaptive timeout fires (the call ran past
   its total budget) — a no-verdict timeout that is not stream-idle, the
   class the OLD stream-idle-only check missed on the 2026-06-14 dogfood
   (`rn-03`), synthesizing a false :rejected."
  [max-total-ms elapsed-ms]
  (let [timeout-message (str "Hard timeout: exceeded " max-total-ms "ms limit")
        message (str "Adaptive timeout: " timeout-message
                     " (type: hard-limit, elapsed: " elapsed-ms "ms)")]
    {:type backend-timeout-type
     :message message
     :timeout {:type :hard-limit
               :message timeout-message
               :elapsed-ms elapsed-ms
               :max-ms max-total-ms}}))

(defn- ^{:stratum 1} invoke-reviewer-with-outputs
  "Invoke a gate-less reviewer on `input` (default `sample-artifact`) whose
   LLM returns `outputs` in order, one per call. Returns the agent result
   and the number of LLM calls made. `context` defaults to `{}`."
  ([outputs] (invoke-reviewer-with-outputs sample-artifact outputs))
  ([input outputs] (invoke-reviewer-with-outputs {} input outputs))
  ([context input outputs]
   (let [remaining (atom outputs)
         calls (atom 0)]
     (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                   llm/chat (fn [_client _prompt _opts]
                              (let [content (first @remaining)]
                                (swap! calls inc)
                                (swap! remaining rest)
                                (mock-llm-response content)))
                   llm/success? :success?
                   llm/get-content :content]
       {:result (core/invoke (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                        :gates []})
                             context input)
        :llm-calls @calls}))))

;------------------------------------------------------------------------------ Core functionality tests
(deftest ^{:stratum 1} test-create-reviewer
  (testing "Create reviewer with default configuration"
    (let [reviewer (reviewer/create-reviewer)]
      (is (some? reviewer)
          "Should create reviewer instance")
      (is (= :reviewer (:role reviewer))
          "Role should be :reviewer")))

  (testing "Create reviewer with custom gates"
    (let [custom-gates [(passing-gate :gate1)
                        (passing-gate :gate2)]
          reviewer (reviewer/create-reviewer {:gates custom-gates})]
      (is (some? reviewer)
          "Should create reviewer with custom gates")))

  (testing "Create reviewer with strict mode"
    (let [reviewer (reviewer/create-reviewer {:strict true})]
      (is (some? reviewer)
          "Should create strict reviewer"))))

(deftest ^{:stratum 1} test-reviewer-invoke-all-pass
  (testing "Review with all gates passing"
    (let [gates [(passing-gate :gate1)
                 (passing-gate :gate2)
                 (passing-gate :gate3)]
          reviewer (reviewer/create-reviewer {:gates gates})
          result (core/invoke reviewer {} sample-artifact)]

      (is (response/success? result)
          "Invocation should succeed")

      (let [review (:artifact result)]
        (is (= :approved (:review/decision review))
            "Should be approved when all gates pass")

        (is (= 3 (:review/gates-passed review))
            "Should have 3 passed gates")

        (is (= 0 (:review/gates-failed review))
            "Should have 0 failed gates")

        (is (= 3 (:review/gates-total review))
            "Should have 3 total gates")

        (is (empty? (:review/blocking-issues review))
            "Should have no blocking issues")

        (is (r-artifact/approved? review)
            "approved? helper should return true")))))

(deftest ^{:stratum 1} test-reviewer-invoke-some-fail
  (testing "Review with some gates failing"
    (let [gates [(passing-gate :gate1)
                 (failing-gate :gate2 "Test failure")
                 (passing-gate :gate3)]
          reviewer (reviewer/create-reviewer {:gates gates})
          result (core/invoke reviewer {} sample-artifact)]

      (is (response/success? result)
          "Invocation should succeed")

      (let [review (:artifact result)]
        (is (= :conditionally-approved (:review/decision review))
            "Should be conditionally approved by default")

        (is (= 2 (:review/gates-passed review))
            "Should have 2 passed gates")

        (is (= 1 (:review/gates-failed review))
            "Should have 1 failed gate")

        (is (not (r-artifact/approved? review))
            "approved? should return false")

        (is (r-artifact/conditionally-approved? review)
            "conditionally-approved? should return true")))))

(deftest ^{:stratum 1} test-reviewer-invoke-strict-mode
  (testing "Review with strict mode rejects on any failure"
    (let [gates [(passing-gate :gate1)
                 (failing-gate :gate2 "Test failure")]
          reviewer (reviewer/create-reviewer {:gates gates :strict true})
          result (core/invoke reviewer {} sample-artifact)
          review (:artifact result)]

      (is (= :rejected (:review/decision review))
          "Should be rejected in strict mode")

      (is (r-artifact/rejected? review)
          "rejected? helper should return true")

      (is (seq (:review/blocking-issues review))
          "Should have blocking issues in strict mode"))))

(deftest ^{:stratum 1} test-reviewer-invoke-with-warnings
  (testing "Review with warnings but all passing"
    (let [gates [(passing-gate :gate1)
                 (warning-gate :gate2 "Minor issue")]
          reviewer (reviewer/create-reviewer {:gates gates})
          result (core/invoke reviewer {} sample-artifact)
          review (:artifact result)]

      (is (= :approved (:review/decision review))
          "Should still be approved with warnings")

      (is (seq (:review/warnings review))
          "Should have warnings")

      (is (= 2 (:review/gates-passed review))
          "Both gates should pass"))))

(deftest ^{:stratum 1} test-reviewer-no-llm-usage
  (testing "Reviewer uses no tokens (no LLM)"
    (let [reviewer (reviewer/create-reviewer)
          result (core/invoke reviewer {} sample-artifact)]

      (is (= 0 (get-in result [:metrics :tokens]))
          "Should use 0 tokens - no LLM calls"))))

(deftest ^{:stratum 1} test-reviewer-budgets-against-the-client-model
  ;; The agent config's :model may name another backend's model; a codex
  ;; client that sends no model must not be budgeted against it.
  (doseq [[label client expected]
          [["a codex client with no model" (llm/create-client {:backend :codex}) nil]
           ["a client that names its model"
            (llm/create-client {:backend :claude :model "claude-sonnet-4-6"})
            "claude-sonnet-4-6"]]]
    (testing label
      (let [budget-models (atom [])
            original      context-budget/assemble-within-budget]
        (with-redefs [context-budget/assemble-within-budget
                      (fn [opts]
                        (swap! budget-models conj (:model opts))
                        (original opts))
                      model/resolve-llm-client-for-role (fn [_role c] c)
                      llm/chat (fn [_client _prompt _opts]
                                 (mock-llm-response "not valid edn" :tokens 1))
                      llm/success? :success?
                      llm/get-content :content]
          (core/invoke (reviewer/create-reviewer {:llm-backend client
                                                  :config {:model "claude-opus-4-6"}
                                                  :gates []})
                       {} sample-artifact)
          (is (= [expected] @budget-models)))))))

(deftest ^{:stratum 1} test-reviewer-unparseable-llm-output-is-agent-error
  (testing "given LLM output that does not parse, even on the enumeration retry → an error result with no review"
    (let [calls (atom 0)
          events (atom [])]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/chat (fn [_client _prompt _opts]
                               (swap! calls inc)
                               (mock-llm-response
                                "not valid edn"
                                :tokens unparseable-output-token-count))
                    llm/success? :success?
                    llm/get-content :content
                    log/info (fn [_logger _category event payload]
                               (swap! events conj {:event event :payload payload}))]
        (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                  :gates []})
              result (core/invoke reviewer {} sample-artifact)
              completed (some #(when (= :reviewer/phase-completed (:event %)) %) @events)]
          (is (= 2 @calls) "the first call and one enumeration retry")
          (is (= :error (:status result)))
          (is (nil? (:output result)))
          (is (= :reviewer/parse-failed (get-in result [:error :data :code])))
          (is (= "Reviewer LLM output could not be parsed into a review artifact"
                 (get-in result [:error :message])))
          (is (= :reviewer/parse-failed (get-in completed [:payload :data :error-code])))
          (is (= (* 2 unparseable-output-token-count)
                 (get-in result [:metrics :tokens]))
              "both calls' tokens"))))))

;; ============================================================================
;; LLM vs gate disagreement — observability for the 2026-05-18 dogfood
;; finding (LLM :approved silently overridden by failing internal gates)
;; ============================================================================
(deftest ^{:stratum 1} test-reviewer-emits-gate-overrode-llm-warn-on-disagreement
  ;; When the LLM emits :approved but a deterministic gate fails, the
  ;; final decision flips and the workflow gate fails with no signal
  ;; to the operator about which internal gate caused the override.
  ;; Pin the diagnostic log + the :failing-gate-ids / :gate-overrode-llm?
  ;; fields on :reviewer/review-complete, plus the dedicated
  ;; :reviewer/gate-overrode-llm warn entry.
  (testing ":reviewer/gate-overrode-llm warn fires when LLM :approved becomes final :rejected"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              "```clojure
{:review/decision :approved
 :review/issues []
 :review/summary \"LGTM\"}
```"))
                  llm/success? :success?
                  llm/get-content :content]
      (let [[logger entries] (log/collecting-logger {:min-level :trace})
            failing-gate (loop/custom-gate
                          :always-fails
                          :policy
                          (fn [_artifact _ctx]
                            (loop/fail-result :always-fails :policy
                                              [(loop/make-error :failed
                                                                "deterministic gate")])))
            reviewer (reviewer/create-reviewer
                      {:llm-backend ::mock-backend
                       :gates [failing-gate]
                       :logger logger})
            result (core/invoke reviewer {} sample-artifact)
            complete-entry (some #(when (= :reviewer/review-complete (:log/event %)) %)
                                 @entries)
            override-entry (some #(when (= :reviewer/gate-overrode-llm (:log/event %)) %)
                                 @entries)]
        (is (= :rejected (:review/decision (:artifact result)))
            "baseline: failing internal gate flips LLM :approved → :rejected")
        (is (some? complete-entry)
            ":reviewer/review-complete must fire")
        (is (= [:always-fails] (get-in complete-entry [:data :failing-gate-ids]))
            ":failing-gate-ids on the complete log must name the gate")
        (is (true? (get-in complete-entry [:data :gate-overrode-llm?]))
            ":gate-overrode-llm? must be true when LLM and final differ")
        (is (some? override-entry)
            ":reviewer/gate-overrode-llm warn must fire on disagreement")
        (is (= :approved  (get-in override-entry [:data :llm-decision])))
        (is (= :rejected  (get-in override-entry [:data :final-decision])))
        (is (= [:always-fails] (get-in override-entry [:data :failing-gate-ids])))))))

;; Gate-decision and gate-result->feedback tests moved to
;; reviewer/gates_test.clj (PR-D).
(deftest ^{:stratum 1} test-reviewer-no-override-warn-when-gates-and-llm-agree
  (testing "no :reviewer/gate-overrode-llm warn when LLM and gates agree on :approved"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              "```clojure
{:review/decision :approved
 :review/issues []
 :review/summary \"LGTM\"}
```"))
                  llm/success? :success?
                  llm/get-content :content]
      (let [[logger entries] (log/collecting-logger {:min-level :trace})
            reviewer (reviewer/create-reviewer
                      {:llm-backend ::mock-backend
                       :gates []
                       :logger logger})
            _result (core/invoke reviewer {} sample-artifact)
            complete-entry (some #(when (= :reviewer/review-complete (:log/event %)) %)
                                 @entries)
            override-entry (some #(when (= :reviewer/gate-overrode-llm (:log/event %)) %)
                                 @entries)]
        (is (false? (get-in complete-entry [:data :gate-overrode-llm?])))
        (is (empty? (get-in complete-entry [:data :failing-gate-ids])))
        (is (nil? override-entry)
            "no warn when LLM and gates agree — keeps the signal high-value")))))

;; Schema validation tests moved to reviewer/artifact_test.clj (PR-G).
;; review-summary, decision predicates, and get-* accessor tests moved to
;; reviewer/artifact_test.clj (PR-G).
;; test-validate-review-artifact also moved (it covers artifact/validate-).
;------------------------------------------------------------------------------ Integration tests
(deftest ^{:stratum 1} test-reviewer-with-real-gates
  (testing "Review with syntax gate"
    (let [gates [(loop/syntax-gate)]
          reviewer (reviewer/create-reviewer {:gates gates})
          valid-artifact {:artifact/type :code
                          :artifact/content {:code/files [{:path "src/valid.clj"
                                                           :content "(ns valid)\n(defn f [] 1)"
                                                           :action :create}]}}
          result (core/invoke reviewer {} valid-artifact)]

      (is (response/success? result))
      ;; Note: actual gate behavior depends on loop implementation
      (is (some? (:artifact result))
          "Should return review artifact")))

  (testing "Review with multiple real gates"
    (let [gates [(loop/syntax-gate)
                 (loop/lint-gate)
                 (loop/policy-gate :security {:policies [:no-secrets]})]
          reviewer (reviewer/create-reviewer {:gates gates})
          result (core/invoke reviewer {} sample-artifact)]

      (is (response/success? result))
      (is (= 3 (get-in result [:artifact :review/gates-total]))
          "Should run all 3 gates"))))

;------------------------------------------------------------------------------ Edge case tests
(deftest ^{:stratum 1} test-reviewer-with-no-gates
  (testing "Review with no gates should approve"
    (let [reviewer (reviewer/create-reviewer {:gates []})
          result (core/invoke reviewer {} sample-artifact)
          review (:artifact result)]

      (is (= :approved (:review/decision review))
          "Should approve when no gates configured")
      (is (= 0 (:review/gates-total review))))))

(deftest ^{:stratum 1} test-reviewer-with-gate-exception
  (testing "Review handles gate exceptions gracefully"
    (let [error-gate (loop/custom-gate :error-gate :test
                                       (fn [_artifact _context]
                                         (throw (Exception. "Gate crashed"))))
          reviewer (reviewer/create-reviewer {:gates [error-gate]})
          result (core/invoke reviewer {} sample-artifact)]

      (is (response/success? result)
          "Should succeed even when gate throws")

      (let [review (:artifact result)]
        ;; Gate exception should be captured and treated as failure
        (is (= 1 (:review/gates-failed review))
            "Exception should be treated as gate failure")))))

(deftest ^{:stratum 1} test-reviewer-metrics
  (testing "Reviewer returns proper metrics"
    (let [gates [(passing-gate :gate1)
                 (failing-gate :gate2 "fail")]
          reviewer (reviewer/create-reviewer {:gates gates})
          result (core/invoke reviewer {} sample-artifact)
          metrics (:metrics result)]

      (is (= 1 (:gates-passed metrics)))
      (is (= 1 (:gates-failed metrics)))
      (is (= 2 (:gates-total metrics)))
      (is (number? (:duration-ms metrics)))
      (is (= 0 (:tokens metrics))
          "Should report 0 tokens"))))

;------------------------------------------------------------------------------ Repair-loop progress detection
;;
;; Pure-fingerprint cases (review-fingerprint, stagnated?, gate-only-mode,
;; whitespace-normalization, etc.) moved to the
;; :detector/repair-loop port at
;; components/progress-detector/test/ai/miniforge/progress_detector/detectors/repair_loop_test.clj
;; per Stage 2 spec. The agent.reviewer namespace no longer hosts the
;; fingerprint logic, so the tests live with the detector.
(deftest ^{:stratum 1} reviewer-progress-monitor-thresholds-loaded-test
  ;; Guards the reviewer's total budget at the reviewer boundary: a
  ;; regression in prompt loading or create-reviewer-progress-monitor
  ;; would otherwise let :max-total-ms silently drift back to a
  ;; too-tight default. Mirrors planner-progress-monitor-thresholds-loaded-test
  ;; in planner_test.clj.
  (testing "given reviewer.edn → :progress-monitor passed to LLM carries its total budget"
    (let [captured (atom nil)
          parseable-review (str "```clojure\n"
                                "{:review/decision :approved\n"
                                " :review/summary \"ok\"}\n"
                                "```")]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:success? true
                                :content parseable-review
                                :tokens 1})
                    llm/chat-stream (fn [_client _prompt _on-chunk opts]
                                      (reset! captured opts)
                                      {:success? true
                                       :content parseable-review
                                       :tokens 1})
                    llm/success? :success?
                    llm/get-content :content]
        (let [reviewer (reviewer/create-reviewer
                        {:llm-backend ::mock-backend
                         :gates       []})]
          (core/invoke reviewer {} sample-artifact)
          (is (some? @captured) "LLM client should have been called")
          (let [monitor (:progress-monitor @captured)]
            (is (some? monitor)
                ":progress-monitor opt must reach the LLM client")
            (is (>= (:max-total-ms @monitor) min-total-budget-ms)
                "Total budget must be ≥ min-total-budget-ms — covers heavy reviews")))))))

(deftest ^{:stratum 1} reviewer-system-prompt-includes-behavior-addendum-test
  ;; Pins the wiring added so the reviewer agent actually sees the
  ;; standards rules that `phase/load-and-filter-behaviors` produces
  ;; for the :review phase. Without this, every rule violation we've
  ;; added (localization 050, named-constants 006, no-dead-code 008,
  ;; result-handling 003, …) stays invisible to the reviewer and
  ;; slips past review the same way the 2026-05-20 #940 / #941
  ;; localization gaps did.
  (testing ":task/behavior-addendum on the input is appended to the LLM :system opt"
    (let [captured (atom nil)
          parseable-review (str "```clojure\n"
                                "{:review/decision :approved\n"
                                " :review/summary \"ok\"}\n"
                                "```")
          addendum "\n\n## Policy Rules — Required Behaviors\n\n1. Test rule body."]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:success? true
                                :content parseable-review
                                :tokens 1})
                    llm/success? :success?
                    llm/get-content :content]
        (let [reviewer (reviewer/create-reviewer
                        {:llm-backend ::mock-backend
                         :gates       []})
              input    (assoc sample-artifact
                              :task/behavior-addendum addendum)]
          (core/invoke reviewer {} input)
          (is (some? @captured) "LLM client should have been called")
          (let [system-prompt (:system @captured)]
            (is (string? system-prompt))
            (is (clojure.string/includes? system-prompt "Policy Rules")
                "appended addendum must surface in the LLM :system opt — the whole point of the wiring")
            (is (clojure.string/includes? system-prompt "Test rule body.")
                "rule body text must reach the LLM verbatim")))))))

(deftest ^{:stratum 1} reviewer-system-prompt-empty-when-no-addendum-test
  (testing "absent :task/behavior-addendum is treated as empty — no nil concat"
    (let [captured (atom nil)
          parseable-review (str "```clojure\n"
                                "{:review/decision :approved\n"
                                " :review/summary \"ok\"}\n"
                                "```")]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:success? true
                                :content parseable-review
                                :tokens 1})
                    llm/success? :success?
                    llm/get-content :content]
        (let [reviewer (reviewer/create-reviewer
                        {:llm-backend ::mock-backend
                         :gates       []})]
          (core/invoke reviewer {} sample-artifact)
          (is (some? @captured))
          (let [system-prompt (:system @captured)]
            (is (string? system-prompt)
                ":system must always be a string (default \"\" when no addendum)")
            ;; The base prompt is unchanged when no addendum is appended;
            ;; assertion is just that we didn't NPE or get nil.
            (is (pos? (count system-prompt)))))))))

(deftest ^{:stratum 1} test-reviewer-filters-out-of-scope-issues-before-verdict
  (testing "LLM findings outside the task scope are moved to observations and do not block"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response scope-test-review-content))
                  llm/success? :success?
                  llm/get-content :content]
      (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                :gates []})
            input    (assoc sample-artifact
                            :task/scope ["components/foo/src"])
            result   (core/invoke reviewer {} input)
            review   (:artifact result)
            issues   (vec (:review/issues review))
            out      (vec (:review/out-of-scope-observations review))]
        (is (= 1 (count issues))
            "only the in-scope blocker remains as a verdict-driving issue")
        (is (= "in-scope blocker" (:description (first issues))))
        (is (= 1 (count out))
            "the adjacent-file blocker is preserved as an advisory observation")
        (is (= "adjacent-file blocker" (:description (first out))))))))

(deftest ^{:stratum 1} test-the-review-prompt-keeps-sheds-or-overflows-the-window
  (testing "given a model with no known window → nothing sheds and the full bodies stay inlined"
    (let [r (assemble-review-within-budget (review-input (code-artifact 1 100))
                                           "system" "no-such-model" 0)]
      (is (false? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) (apply str (repeat 100 \x))))))

  (testing "given a small artifact under the window → it is not shed"
    (let [r (assemble-review-within-budget (review-input (code-artifact 1 100))
                                           "system" "codellama-34b" 0)]
      (is (false? (:shed? r)))
      (is (str/includes? (:user-prompt r) (apply str (repeat 100 \x))))))

  (testing "given an artifact that overflows the window → its bodies shed to a
            manifest that keeps the path and the context_read hint, the prompt
            fits, and the file count is reported"
    (let [r (assemble-review-within-budget (review-input (code-artifact 1 300000))
                                           "system" "codellama-34b" 0)]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (= 1 (:file-count r)))
      (is (< (:est-final r) (:est-full r)))
      (is (str/includes? (:user-prompt r) "src/f0.clj"))
      (is (str/includes? (:user-prompt r) "context_read"))
      (is (not (str/includes? (:user-prompt r) (apply str (repeat 5000 \x)))))))

  (testing "given a change with a diff against its base → the full prompt carries
            the diff and the shed prompt leaves it out with the bodies"
    (let [with-diff (fn [artifact]
                      (assoc (review-input artifact) :task/base-diff "+(def diff-marker 1)"))
          full      (assemble-review-within-budget (with-diff (code-artifact 1 100))
                                                   "system" "codellama-34b" 0)
          shed      (assemble-review-within-budget (with-diff (code-artifact 1 300000))
                                                   "system" "codellama-34b" 0)]
      (is (false? (:shed? full)))
      (is (str/includes? (:user-prompt full) "diff-marker"))
      (is (true? (:shed? shed)))
      (is (not (str/includes? (:user-prompt shed) "diff-marker")))))

  (testing "given a reserve that drops the effective window below the estimate →
            a prompt that fits the full window sheds"
    (let [input      (review-input (code-artifact 1 50000))
          no-reserve (assemble-review-within-budget input "system" "codellama-34b" 0)
          window     (:window no-reserve)
          est        (:est-full no-reserve)
          reserve    (+ (- window est) 1000)
          reserved   (assemble-review-within-budget input "system" "codellama-34b" reserve)]
      (is (false? (:shed? no-reserve)) "fits the full window with no reserve")
      (is (true? (:shed? reserved)) "reserve pushes it past the effective window")
      (is (false? (:reserve-clamped? reserved)))
      (is (= (- window reserve) (:effective-window reserved)))))

  (testing "given reviewer.edn's inline cap set to 0.5 → a prompt that fits the
            window but passes half of it sheds, and the budget reports that cap"
    (with-redefs [llm/context-window-for-model-id (fn [_] 200)
                  llm/prompt-size-telemetry (fn [_ user]
                                              {:estimated-input-tokens
                                               (if (str/includes? user "xxxxxxxxxx") 150 20)})]
      (let [input (review-input (code-artifact 1 100))
            shipped (assemble-review-within-budget input "system" "a-model" 0)
            capped (with-redefs [reviewer-prompts/reviewer-window
                                 {:reserve 0 :max-inline-fraction 0.5}]
                     (assemble-review-within-budget input "system" "a-model" 0))]
        (is (false? (:shed? shipped)) "the shipped cap of 1.0 keeps a prompt under the window")
        (is (= 200 (:inline-cap shipped)))
        (is (true? (:shed? capped)))
        (is (false? (:over-after-shed? capped)))
        (is (= 100 (:inline-cap capped))))))

  (testing "given no inlined file bodies and a huge description → over after the
            shed, with nothing shed"
    (let [r (assemble-review-within-budget
             {:task/title "T" :task/scope ["src"]
              :task/description (apply str (repeat 300000 \y))
              :task/artifact {:code/files []}}
             "system" "codellama-34b" 0)]
      (is (false? (:shed? r)))
      (is (true? (:over-after-shed? r))))))

(deftest ^{:stratum 1} test-split-review-refusal-skips-the-retry
  (testing "split 1 unparseable, split 2 refused: the review fails with the refusal, with no retry and no other LLM call"
    (let [sessions (atom 0)
          calls (atom 0)
          refusal {:success false :error {:type "session-files-refused" :message "refused: no session files"}}
          ;; Split 1 ran without reporting its usage or a cost, as a cut stream does.
          call! (fn [& _] (swap! calls inc) (mock-llm-response "not a review" :tokens 0 :usage-unavailable? true))
          addendum "\n\n## Policy Rules — Required Behaviors\n\n1. RULE-1: a.\n\n2. RULE-2: b.\n\n3. RULE-3: c."]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/context-window-for-model-id (fn [_] 200)
                    llm/prompt-size-telemetry
                    (fn [system user-prompt]
                      {:estimated-input-tokens
                       (+ 40 (* 30 (count (re-seq #"RULE-" system)))
                          (if (str/includes? user-prompt "_File bodies omitted") 5 80))})
                    ;; The first session runs; every later one is refused.
                    artifact-session/with-readonly-session
                    (fn [_context body-fn]
                      {:llm-result (if (= 1 (swap! sessions inc)) (body-fn {}) refusal)})
                    llm/chat call!
                    llm/chat-stream call!
                    llm/success? :success?
                    llm/get-content :content]
        (let [result (core/invoke (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                             :gates [(passing-gate :policy-check)]})
                                  {} (assoc (review-input (code-artifact 1 5000))
                                            :task/behavior-addendum addendum))]
          (is (< 1 @sessions) "the review was split")
          (is (= 1 @calls) "split 1's call; a refused session gets no retry")
          (is (= :error (:status result)))
          (is (str/includes? (str (get-in result [:error :message])) "refused: no session files"))
          (is (true? (get-in result [:metrics :usage-unavailable?])) "split 1's unreported usage is kept")
          (is (true? (get-in result [:metrics :cost-unavailable?])) "split 1's unreported cost is kept"))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-enumeration-retry-runs-in-its-own-read-only-session
  (testing "given a rejection that names no blocking finding → the retry runs in
            a read-only session with the reviewer's tools, on its own clock"
    (let [sessions (atom 0)
          calls (atom [])
          outputs [(pr-str {:review/decision :rejected :review/summary "no" :review/issues []})
                   (pr-str {:review/decision :approved :review/summary "ok" :review/issues []})]]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    artifact-session/with-readonly-session (counting-readonly-session sessions)
                    llm/chat (scripted-chat calls outputs)
                    llm/success? :success?
                    llm/get-content :content]
        (let [result (core/invoke (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                             :gates []})
                                  {} sample-artifact)
              [review-opts retry-opts] @calls]
          (is (= 2 @sessions) "the review and its retry each open a session")
          (is (= 2 (count @calls)))
          (is (= @#'r-session/reviewer-disallowed-tools (:disallowed-tools retry-opts)))
          (is (not (identical? (:progress-monitor review-opts) (:progress-monitor retry-opts)))
              "the retry does not get only what is left of the review's time")
          (is (>= (:max-total-ms @(:progress-monitor retry-opts)) min-total-budget-ms)
              "the retry gets the reviewer's whole time budget")
          (is (= :approved (get-in result [:output :review/decision]))))))))

(deftest ^{:stratum 2} test-enumeration-retry-answers-join-the-review-answers
  (let [review-answer {:peg-id "p" :answer "no" :timestamp "t1"}
        retry-answer  {:peg-id "p" :answer "yes" :timestamp "t2"}
        rejection     (pr-str {:review/decision :rejected :review/summary "no" :review/issues []})
        approval      (pr-str {:review/decision :approved :review/summary "ok" :review/issues []})
        review-record {:codex-answers [review-answer] :codex-answer-log :recorded}]
    (testing "given a review and its retry that each record an answer → both
              answers, the review's first"
      (let [retry-record {:codex-answers [retry-answer] :codex-answer-log :recorded}
            chat         (scripted-chat (atom []) [rejection approval])
            result       (invoke-reviewer-with-session-answers chat [review-record retry-record])]
        (is (= [review-answer retry-answer] (:codex-answers result)))
        (is (= :recorded (:codex-answer-log result)))))
    (testing "given an unreadable review whose retry lists no blocker and tears
              its answer log → the torn log is kept"
      (let [retry-record {:codex-answers nil :codex-answer-log :unreadable}
            chat         (scripted-chat (atom []) ["not valid edn" rejection])
            result       (invoke-reviewer-with-session-answers chat [review-record retry-record])]
        (is (= :error (:status result)) "the retry lists no blocker, so there is no review")
        (is (= [review-answer] (:codex-answers result)))
        (is (= :unreadable (:codex-answer-log result))
            "the retry's lost answers must not read as a complete record")))))

(deftest ^{:stratum 2} test-reviewer-judges-dag-task-writes-outside-planned-files
  (testing "given a DAG task that writes a file its plan did not name → a blocking
            finding there blocks; one in a file the task left alone stays advisory"
    (let [user-prompt (atom nil)]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/chat (fn [_client prompt _opts]
                               (reset! user-prompt prompt)
                               (mock-llm-response (review-content unplanned-write-review)))
                    llm/success? :success?
                    llm/get-content :content]
        (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                  :gates []})
              input    (dag-review-input [planned-file] [planned-file unplanned-file])
              review   (:artifact (core/invoke reviewer {} input))]
          (is (= :changes-requested (:review/decision review)))
          (is (= ["unplanned-write blocker"] (mapv :description (:review/issues review))))
          (is (= ["unplanned-write blocker"] (:review/blocking-issues review)))
          (is (= ["untouched-file blocker"]
                 (mapv :description (:review/out-of-scope-observations review))))
          (is (str/includes? @user-prompt (str "- " unplanned-file "\n"))
              "the prompt's scope lists the unplanned write, so the LLM reports
               findings there as issues"))))))

(deftest ^{:stratum 2} test-reviewer-uses-parseable-content-even-when-backend-flags-failure
  (testing "parseable review content still drives the decision when backend success? is false"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              valid-review-content
                              :success? false
                              :tokens parseable-backend-failure-token-count
                              :error {:message "artifact file not found"}))
                  llm/success? :success?
                  llm/get-content :content
                  llm/get-error :error]
      (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                :gates []})
            result (core/invoke reviewer {} sample-artifact)
            review (:artifact result)]
        (is (= :changes-requested (:review/decision review)))
        (is (some #{valid-review-blocking-description} (:review/blocking-issues review)))
        (is (= parseable-backend-failure-token-count
               (get-in result [:metrics :tokens])))))))

(deftest ^{:stratum 2} test-reviewer-parseable-enumeration-retry-is-the-review
  (testing "given unparseable output, then a parseable enumeration retry → the retried review"
    (let [{:keys [result]} (invoke-reviewer-with-outputs
                            ["not valid edn" valid-review-content])]
      (is (= :success (:status result)))
      (is (= :changes-requested (get-in result [:output :review/decision])))
      (is (some #{valid-review-blocking-description}
                (get-in result [:output :review/blocking-issues]))))))

(deftest ^{:stratum 2} test-reviewer-unenumerated-enumeration-retry-is-agent-error
  (testing "given unparseable output, then a retry that rejects without enumerating findings → an error result with no review"
    (let [unenumerated-rejection (pr-str {:review/decision :rejected :review/issues []})
          {:keys [result llm-calls]} (invoke-reviewer-with-outputs
                                      ["not valid edn" unenumerated-rejection])]
      (is (= 2 llm-calls) "the first call and one enumeration retry")
      (is (= :error (:status result)))
      (is (nil? (:output result)))
      (is (= :reviewer/parse-failed (get-in result [:error :data :code]))))))

(deftest ^{:stratum 2} test-reviewer-warnings-only-rejection-is-conditional-approval
  (testing "given a rejection with warnings only → a conditional approval that keeps the warning, with no retry"
    (let [warnings-only (pr-str {:review/decision :changes-requested
                                 :review/issues [{:severity :warning
                                                  :description "missing edge case"}]})
          {:keys [result llm-calls]} (invoke-reviewer-with-outputs [warnings-only])]
      (is (= 1 llm-calls) "no enumeration retry")
      (is (= :success (:status result)))
      (is (= :conditionally-approved (get-in result [:output :review/decision])))
      (is (empty? (get-in result [:output :review/blocking-issues])))
      (is (= ["missing edge case"] (get-in result [:output :review/warnings]))))))

(deftest ^{:stratum 2} test-reviewer-approval-listing-a-blocker-requests-changes
  (testing "given an approval or a conditional approval that lists a :blocking
            issue → changes requested with the blocker kept, and no retry"
    (doseq [decision [:approved :conditionally-approved]]
      (let [approval (approval-listing-a-blocker decision "src/example.clj" "unhandled nil")
            {:keys [result llm-calls]} (invoke-reviewer-with-outputs [approval])]
        (is (= 1 llm-calls) "no enumeration retry")
        (is (= :success (:status result)))
        (is (= :changes-requested (get-in result [:output :review/decision])) (pr-str decision))
        (is (= ["unhandled nil"] (get-in result [:output :review/blocking-issues])))))))

(deftest ^{:stratum 2} test-reviewer-approval-of-a-dag-write-with-a-blocker-requests-changes
  (testing "given a DAG review that approves while listing a blocker in a file
            the task wrote outside its plan → changes requested; given the
            blocker in a file the task left alone → the approval stands"
    (doseq [[file decision] [[unplanned-file :changes-requested]
                             [untouched-file :approved]]]
      (let [approval (approval-listing-a-blocker :approved file "lookup_policy is not in :common")
            input    (dag-review-input [planned-file] [planned-file unplanned-file])
            review   (get-in (invoke-reviewer-with-outputs input [approval]) [:result :output])]
        (is (= decision (:review/decision review)) file)))))

(deftest ^{:stratum 2} test-reviewer-rejection-naming-a-blocker-string-stands
  (testing "given a rejection with warnings that also names a blocker as a string → the rejection stands"
    (let [string-blocker (pr-str {:review/decision :changes-requested
                                  :review/issues [{:severity :warning
                                                   :description "missing edge case"}]
                                  :review/blocking-issues ["real blocker"]})
          {:keys [result llm-calls]} (invoke-reviewer-with-outputs
                                      [string-blocker string-blocker])]
      (is (= 2 llm-calls) "the first call and one enumeration retry")
      (is (= :changes-requested (get-in result [:output :review/decision]))))))

(deftest ^{:stratum 2} test-reviewer-review-without-a-decision-is-not-approved
  (testing "given two responses that give no decision → not a conditional approval"
    (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs ["{}" "{}"])]
      (is (= 2 llm-calls) "the first call and one enumeration retry")
      (is (= :changes-requested (get-in result [:output :review/decision]))))))

(deftest ^{:stratum 2} test-spec-review-approval-stands-on-evidence-that-holds
  (testing "given an approval citing evidence that holds → the approval, with no retry"
    (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs spec-review-input [evidenced-approval])]
      (is (= 1 llm-calls))
      (is (= :approved (get-in result [:output :review/decision])))))
  (testing "given an approval citing no evidence, then one citing evidence that holds → the second approval"
    (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs spec-review-input [unevidenced-approval evidenced-approval])]
      (is (= 2 llm-calls) "the first call and one evidence retry")
      (is (= :approved (get-in result [:output :review/decision])))))
  (testing "given two approvals citing no evidence → changes requested, naming the criterion"
    (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs spec-review-input [unevidenced-approval unevidenced-approval])
          review (:output result)]
      (is (= 2 llm-calls) "the first call and one evidence retry")
      (is (= :changes-requested (:review/decision review)))
      (is (some #(str/includes? % "Acceptance criterion 1") (:review/blocking-issues review)))
      (is (= (:review/blocking-issues review) (mapv :description (:review/issues review)))
          "each finding once, in the review's issues: the implementer's repair feedback"))))

(deftest ^{:stratum 2} test-spec-review-with-no-backend-is-approved-only-without-evidence-asked-for
  (testing "given no LLM backend → changes requested with one blocker and repair issue when evidence is asked for, else the gates' approval"
    (doseq [[input decision finding-count] [[spec-review-input :changes-requested 1] [(dissoc spec-review-input :task/criteria-evidence?) :approved 0]]]
      (let [review (:artifact (core/invoke (reviewer/create-reviewer {:llm-backend nil}) {} input))]
        (is (= [decision finding-count finding-count] [(:review/decision review) (count (:review/blocking-issues review)) (count (:review/issues review))]))))))

(deftest ^{:stratum 2} test-spec-review-reads-a-file-the-change-left-alone-from-its-worktree
  (let [repo     (fs/create-temp-dir {:prefix "reviewer-evidence-"})
        approval (pr-str (assoc-in (edn/read-string evidenced-approval) [:review/criteria-evidence 0 :file] audit-path))]
    (try
      (fs/create-dirs (fs/parent (fs/path repo audit-path)))
      (spit (str (fs/path repo audit-path)) (get-in spec-review-input [:task/artifact :code/files 0 :content]))
      (testing "given an approval citing that file, in the run's worktree under either key → the approval, with no retry"
        (doseq [worktree-key [:execution/worktree-path :worktree-path]]
          (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs
                                            {worktree-key (str repo)} spec-review-input [approval])]
            (is (= 1 llm-calls))
            (is (= :approved (get-in result [:output :review/decision]))))))
      (testing "given the same approvals with no worktree, or in a governed run, whose host worktree holds the base → changes requested"
        (doseq [context [{} {:execution/mode :governed :execution/worktree-path (str repo)}]]
          (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs context spec-review-input [approval approval])]
            (is (= 2 llm-calls) "the first call and one evidence retry")
            (is (= :changes-requested (get-in result [:output :review/decision]))))))
      (finally (fs/delete-tree repo)))))

(deftest ^{:stratum 2} test-spec-review-retry-decides-over-a-warnings-only-reading
  (testing "given a warnings-only rejection citing no evidence, then a rejection naming a blocker → changes requested with that blocker"
    (let [{:keys [result llm-calls]} (invoke-reviewer-with-outputs spec-review-input [warnings-only-rejection ledger-rejection])]
      (is (= 2 llm-calls) "the first call and one evidence retry")
      (is (= :changes-requested (get-in result [:output :review/decision])))
      (is (= [ledger-blocker] (get-in result [:output :review/blocking-issues])))))
  (testing "given an approval citing no evidence, then a warnings-only rejection citing evidence that holds → a conditional approval"
    (let [retry (merged-review evidenced-approval warnings-only-rejection)
          {:keys [result llm-calls]} (invoke-reviewer-with-outputs spec-review-input [unevidenced-approval retry])]
      (is (= 2 llm-calls) "the first call and one evidence retry")
      (is (= :conditionally-approved (get-in result [:output :review/decision]))))))

;; parse-review-response tests (incl. malformed-issue, nil-line, all-nil-
;; optional) moved to reviewer/llm_response_test.clj (PR-F).
(deftest ^{:stratum 2} test-reviewer-timeout-only-parseable-failure-is-agent-error
  (testing "timeout-only parsed review failures do not become rejected code-review artifacts"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              (timeout-only-review-content
                               (adaptive-timeout-message backend-timeout-elapsed-ms))
                              :success? false
                              :tokens timeout-review-token-count
                              :error {:message (adaptive-timeout-message backend-timeout-elapsed-ms)}))
                  llm/success? :success?
                  llm/get-content :content
                  llm/get-error :error]
      (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                :gates []})
            result (core/invoke reviewer {} sample-artifact)]
        (is (= :error (:status result)))
        (is (= (adaptive-timeout-message backend-timeout-elapsed-ms)
               (get-in result [:error :message])))
        (is (= :reviewer/backend-timeout
               (get-in result [:error :data :code])))
        (is (= timeout-review-token-count
               (get-in result [:metrics :tokens])))))))

(deftest ^{:stratum 2} test-reviewer-timeout-only-parseable-success-wrapper-is-agent-error
  (testing "timeout-only parsed review failures are treated as backend errors even when the wrapper reports success"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              (timeout-only-review-content
                               (wrapped-timeout-message wrapped-timeout-elapsed-ms)
                               [(review-gate-feedback)
                                (review-gate-feedback)])
                              :success? true
                              :tokens timeout-success-wrapper-token-count))
                  llm/success? :success?
                  llm/get-content :content
                  llm/get-error (constantly nil)]
      (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                :gates []})
            result (core/invoke reviewer {} sample-artifact)]
        (is (= :error (:status result)))
        (is (= (wrapped-timeout-message wrapped-timeout-elapsed-ms)
               (get-in result [:error :message])))
        (is (= :reviewer/backend-timeout
               (get-in result [:error :data :code])))
        (is (= timeout-success-wrapper-token-count
               (get-in result [:metrics :tokens])))))))

(deftest ^{:stratum 2} test-reviewer-boundary-stream-idle-is-agent-error
  ;; The 2026-06-05 dogfood (`adhoc-944448986`) shape: the reviewer LLM
  ;; stream-idle'd at 360s and returned NO parsed review (parse-failed),
  ;; only the LLM-error's `:timeout {:type :stream-idle}`. The OLD
  ;; `timeout-only-review?` predicate read from the parsed review map
  ;; and so could not fire — the framework then promoted the timeout
  ;; text into `:review/blocking-issues` via the parse-failed branch
  ;; and synthesized a false `:rejected`, which the `:review-approved`
  ;; gate (correctly given the verdict it received) failed.
  ;;
  ;; With the boundary-level `result-boundary/stream-idle-error?`
  ;; check wired in, the reviewer must take the `:reviewer/backend-
  ;; timeout` exit — the same path the parseable variants already
  ;; take — instead of producing a false rejection.
  (testing "stream-idle on the LLM-call boundary (no parsed review) → :reviewer/backend-timeout"
    (let [stream-idle-elapsed-ms 360087
          err (stream-idle-llm-error stream-idle-elapsed-ms)]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/chat (fn [_client _prompt _opts]
                               (mock-llm-response ""
                                                  :success? false
                                                  :tokens timeout-review-token-count
                                                  :error err))
                    llm/success? :success?
                    llm/get-content :content
                    llm/get-error :error]
        (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                  :gates []})
              result (core/invoke reviewer {} sample-artifact)]
          (is (= :error (:status result))
              "Stream-idle must surface as an agent-level error, not a synthetic :rejected review")
          (is (= :reviewer/backend-timeout
                 (get-in result [:error :data :code]))
              "Error code must be :reviewer/backend-timeout — distinguishes infra timeout from real defect")
          (is (= (:message err)
                 (get-in result [:error :message]))
              "Error message preserves the adaptive-timeout text verbatim for operator post-mortem")
          (is (= timeout-review-token-count
                 (get-in result [:metrics :tokens])))
          (is (= []
                 (get-in result [:error :data :blocking-issues]))
              "blocking-issues defaults to an empty vector — never nil — when the
               boundary-stream-idle path fires with no parsed review. Downstream
               consumers that pattern-match on sequential data (count, seq, into)
               must not see a surprise nil from the new path.")
          (is (vector? (get-in result [:error :data :blocking-issues]))
              "vector shape preserved end-to-end — pinned because PR #1058 review
               flagged the original implementation returning nil here."))))))

(deftest ^{:stratum 2} test-reviewer-boundary-hard-limit-is-agent-error
  ;; The 2026-06-14 dogfood (`rn-03`) shape: on review cycle #3 the reviewer
  ;; LLM call hit a non-stream-idle adaptive timeout and returned NO parsed
  ;; review. The OLD boundary check tested only `stream-idle-error?`, so this
  ;; fell through to the parse-failed branch — the framework promoted the
  ;; timeout text into `:review/blocking-issues` and synthesized a false
  ;; `:rejected` (decision routed back to IMPLEMENT, wasting a redirect cycle
  ;; "fixing" a non-rejection). The widened `backend-timeout-error?` covers
  ;; `:hard-limit` too, so this must take the same `:reviewer/backend-timeout`
  ;; exit as the stream-idle variant.
  (testing "given a hard-limit timeout on the LLM-call boundary (no parsed review) → :reviewer/backend-timeout"
    (let [err (hard-limit-llm-error hard-limit-max-total-ms hard-limit-elapsed-ms)]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/chat (fn [_client _prompt _opts]
                               (mock-llm-response ""
                                                  :success? false
                                                  :tokens timeout-review-token-count
                                                  :error err))
                    llm/success? :success?
                    llm/get-content :content
                    llm/get-error :error]
        (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                  :gates []})
              result (core/invoke reviewer {} sample-artifact)]
          (is (= :error (:status result))
              "Hard-limit must surface as an agent-level error, not a synthetic :rejected review")
          (is (= :reviewer/backend-timeout
                 (get-in result [:error :data :code]))
              "Error code must be :reviewer/backend-timeout — distinguishes infra timeout from real defect")
          (is (= (:message err)
                 (get-in result [:error :message]))
              "Error message preserves the adaptive-timeout text verbatim for operator post-mortem")
          (is (= []
                 (get-in result [:error :data :blocking-issues]))
              "blocking-issues defaults to an empty vector — never a synthetic rejection"))))))

(deftest ^{:stratum 2} test-reviewer-timeout-only-shape-does-not-hide-real-gate-failures
  (testing "timeout-only classification requires the deterministic gates to approve"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              (timeout-only-review-content
                               (adaptive-timeout-message backend-timeout-elapsed-ms)
                               [])
                              :success? false
                              :tokens timeout-review-token-count
                              :error (backend-timeout-error
                                      (adaptive-timeout-message backend-timeout-elapsed-ms))))
                  llm/success? :success?
                  llm/get-content :content
                  llm/get-error :error]
      (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                :gates [(failing-gate :gate1 "Gate failure")]})
            result (core/invoke reviewer {} sample-artifact)]
        (is (= :success (:status result)))
        (is (not= :reviewer/backend-timeout
                  (get-in result [:error :data :code])))
        (is (= :rejected (get-in result [:artifact :review/decision])))))))

(deftest ^{:stratum 2} test-reviewer-timeout-only-error-emits-phase-completed
  (testing "timeout-only backend errors still emit review phase completion telemetry"
    (let [events (atom [])]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/chat (fn [_client _prompt _opts]
                               (mock-llm-response
                                (timeout-only-review-content
                                 (adaptive-timeout-message backend-timeout-elapsed-ms))
                                :success? false
                                :tokens timeout-review-token-count
                                :error (backend-timeout-error
                                        (adaptive-timeout-message backend-timeout-elapsed-ms)
                                        {:elapsed-ms backend-timeout-elapsed-ms})))
                    llm/success? :success?
                    llm/get-content :content
                    llm/get-error :error
                    log/info (fn [_logger category event payload]
                               (swap! events conj {:category category
                                                   :event event
                                                   :payload payload}))]
        (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                  :gates []})
              result (core/invoke reviewer {} sample-artifact)
              completed-event (some #(when (= :reviewer/phase-completed (:event %)) %) @events)]
          (is (= :error (:status result)))
          (is completed-event)
          (is (= :reviewer/backend-timeout
                 (get-in completed-event [:payload :data :error-code])))
          (is (= :error
                 (get-in completed-event [:payload :data :status]))))))))

(deftest ^{:stratum 2} test-reviewer-timeout-only-error-preserves-backend-metadata
  (testing "timeout-only backend errors preserve normalized backend metadata for post-mortem"
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/chat (fn [_client _prompt _opts]
                             (mock-llm-response
                              (timeout-only-review-content
                               (adaptive-timeout-message backend-timeout-elapsed-ms))
                              :success? false
                              :tokens timeout-review-token-count
                              :stop-reason backend-timeout-stop-reason
                              :num-turns backend-timeout-num-turns
                              :error (backend-timeout-error
                                      (adaptive-timeout-message backend-timeout-elapsed-ms)
                                      {:elapsed-ms backend-timeout-elapsed-ms})))
                  llm/success? :success?
                  llm/get-content :content
                  llm/get-error :error]
      (let [reviewer (reviewer/create-reviewer {:llm-backend ::mock-backend
                                                :gates []})
            result (core/invoke reviewer {} sample-artifact)]
        (is (= :error (:status result)))
        (is (= :reviewer/backend-timeout
               (get-in result [:error :data :code])))
        (is (= backend-timeout-type
               (get-in result [:error :data :type])))
        (is (= backend-timeout-elapsed-ms
               (get-in result [:error :data :elapsed-ms])))
        (is (= backend-timeout-stop-reason
               (get-in result [:error :data :stop-reason])))
        (is (= backend-timeout-num-turns
               (get-in result [:error :data :num-turns])))))))

(deftest ^{:stratum 2} test-reviewer-context-overflow-splits-policy-addendum-across-llm-sessions
  (testing "an over-budget compiled policy addendum is split across multiple
            LLM sessions instead of silently skipping semantic policy review"
    (let [captured-systems (atom [])
          addendum "\n\n## Policy Rules — Required Behaviors\n\n1. RULE-1: check public API boundaries.\n\n2. RULE-2: check prompt templating.\n\n3. RULE-3: check faithful standards application."]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    ;; Reserve clamps to 100; all three rules overflow
                    ;; together, while the base prompt and any one rule fit.
                    llm/context-window-for-model-id (fn [_] 200)
                    llm/prompt-size-telemetry
                    (fn [system user-prompt]
                      {:estimated-input-tokens
                       (+ 40
                          (* 30 (count (re-seq #"RULE-" system)))
                          (if (str/includes? user-prompt "_File bodies omitted")
                            5
                            80))})
                    llm/chat (fn [_ _ opts]
                               (swap! captured-systems conj (:system opts))
                               (mock-llm-response valid-review-content
                                                  :tokens 2))
                    llm/chat-stream (fn [_ _ _ opts]
                                      (swap! captured-systems conj (:system opts))
                                      (mock-llm-response valid-review-content
                                                         :tokens 2))
                    llm/success? :success?
                    llm/get-content :content]
        (let [reviewer (reviewer/create-reviewer
                        {:llm-backend ::mock-backend
                         :gates [(passing-gate :policy-check)]})
              input (assoc (review-input (code-artifact 1 5000))
                           :task/behavior-addendum addendum)
              result (core/invoke reviewer {} input)]
          (is (= :success (:status result)))
          (is (< 1 (count @captured-systems))
              "policy application must be split into multiple LLM sessions")
          (doseq [rule ["RULE-1" "RULE-2" "RULE-3"]]
            (is (= 1 (count (filter #(str/includes? % rule)
                                    @captured-systems)))
                (str rule " should be applied by exactly one split session")))
          (is (= 1 (get-in result [:metrics :gates-passed]))
              "deterministic gates still run alongside split LLM review")
          (is (= (* 2 (count @captured-systems))
                 (get-in result [:metrics :tokens]))
              "token accounting sums every split LLM session"))))))

(deftest ^{:stratum 2} test-reviewer-irreducible-context-overflow-applies-gates-without-llm
  (testing "irreducible context overflow skips the doomed LLM call but still
            runs deterministic policy gates"
    (let [llm-called? (atom false)]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                    llm/context-window-for-model-id (fn [_] 100)
                    llm/chat (fn [_ _ _]
                               (reset! llm-called? true)
                               (mock-llm-response valid-review-content))
                    llm/chat-stream (fn [_ _ _ _]
                                      (reset! llm-called? true)
                                      (mock-llm-response valid-review-content))]
        (let [reviewer (reviewer/create-reviewer
                        {:llm-backend ::mock-backend
                         :gates [(passing-gate :policy-check)]})
              result (core/invoke reviewer {} sample-artifact)]
          (is (false? @llm-called?) "the doomed LLM call is skipped")
          (is (= :error (:status result))
              "returns an infra failure, not a review verdict")
          (is (= :reviewer/context-overflow
                 (get-in result [:error :data :code])))
          (is (= 1 (get-in result [:metrics :gates-passed]))
              "the deterministic policy gate still ran")
          (is (= 0 (get-in result [:metrics :tokens]))))))))
