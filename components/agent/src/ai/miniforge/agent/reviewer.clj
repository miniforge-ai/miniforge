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
(ns ai.miniforge.agent.reviewer
  "Reviewer agent implementation.
   Performs LLM-backed semantic code review plus deterministic gate validation.
   Falls back to gate-only review when no LLM backend is available."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.reviewer.addendum :as addendum]
   [ai.miniforge.agent.reviewer.artifact :as artifact]
   [ai.miniforge.agent.reviewer.combine :as combine]
   [ai.miniforge.agent.reviewer.evidence-gate :as evidence-gate]
   [ai.miniforge.agent.reviewer.gates :as gates]
   [ai.miniforge.agent.reviewer.issues :as issues]
   [ai.miniforge.agent.reviewer.llm-response :as llm-response]
   [ai.miniforge.agent.reviewer.prompts :as reviewer-prompts]
   [ai.miniforge.agent.reviewer.scope :as scope]
   [ai.miniforge.agent.reviewer.session :as session]
   [ai.miniforge.agent.role-config :as role-config]
   [ai.miniforge.agent.specialized :as specialized]
   [ai.miniforge.agent.usage :as usage]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.loop.interface :as loop]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assemble-review-within-budget
  "Reviewer-side N12 §5 budgeting — parallels the planner's
   `assemble-within-budget`. The artifact-under-review's eagerly-inlined
   file bodies are the unbounded contributor: an aggregated DAG integration
   task's full file contents + the reviewer's exploration + the standards
   addendum overflowed the 200k window → the CLI hard-errored 'Prompt is too
   long' and the review phase died. When the assembled prompt would
   overflow, shed those bodies to a manifest the reviewer fetches on demand
   via `context_read` (read-only session, native Read/Grep disallowed; the
   context server reads through to the worktree on a cache miss). The
   standards addendum lives in `effective-system` and is counted toward the
   estimate but never trimmed here — bailing pre-flight is preferred to
   silently dropping enforcement rules. The shed prompt also leaves out
   `:task/base-diff`, which grows with the change. Delegates the ladder to
   `context-budget/assemble-within-budget`."
  [input effective-system model reserve]
  (let [artifact (or (:task/artifact input) input)]
    (context-budget/assemble-within-budget
     {:effective-system effective-system
      :model            model
      :reserve          reserve
      :max-inline-fraction (:max-inline-fraction reviewer-prompts/reviewer-window)
      :build-full       #(reviewer-prompts/build-review-prompt input)
      :build-shed       #(reviewer-prompts/build-review-prompt
                          (dissoc input :task/base-diff)
                          reviewer-prompts/format-artifact-manifest)
      :shed-count       (count (:code/files artifact))})))

(defn- ^{:stratum 0} invoke-reviewer-sessions
  [context llm-client user-prompt on-chunk systems monitor budget-usd max-turns]
  (let [sessions (mapv #(session/invoke-reviewer-with-system
                         context llm-client user-prompt on-chunk %
                         monitor budget-usd max-turns)
                       systems)
        responses (mapv :llm-result sessions)
        normalized (if (= 1 (count responses))
                     (result-boundary/normalize-llm-result
                      {:response (first responses)
                       :parse-response llm-response/parse-review-response})
                     (combine/combine-normalized-review-results
                      (mapv #(result-boundary/normalize-llm-result
                              {:response %
                               :parse-response llm-response/parse-review-response})
                            responses)))]
    (merge normalized (session/answer-record sessions))))

(defn- ^{:stratum 0} merge-retry-record
  "The review's result with a retry's spend merged in. When
   the retry ran, its session's §7.7.2 answers join the review's."
  [normalized spent retry]
  (cond-> (merge normalized spent)
    retry (merge (session/answer-record [normalized retry]))))

(defn- ^{:stratum 0} warnings-only-reading? [gate-blocking call decision in-scope-issues]
  (let [review (:parsed-content call)]
    (llm-response/warnings-only-rejection?
     {:llm-decision decision
      :decisions    (or (:session-decisions call) [(:review/decision review)])
      :llm-issues   in-scope-issues
      :blocking     (into (vec gate-blocking) (:review/blocking-issues review))})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recover-review-across-sessions
  "Ask once more for a review, with RETRY-PROMPT. The retry runs as the
   review did, in a read-only session per system with the same tools, but on
   its own progress monitor: the review's monitor may have little of its
   time left. The caller decides whether the retry's review can stand."
  [context llm-client systems on-chunk retry-prompt budget-usd]
  (let [monitor      (reviewer-prompts/create-reviewer-progress-monitor)
        max-turns    (get @reviewer-prompts/reviewer-prompt-data
                          :prompt/enumeration-retry-max-turns
                          reviewer-prompts/default-enumeration-retry-max-turns)]
    (invoke-reviewer-sessions context llm-client retry-prompt on-chunk systems
                              monitor budget-usd max-turns)))

(defn- ^{:stratum 1} usable-evidence-retry [review-scope gate-blocking retry]
  (let [review         (:parsed-content retry)
        decision       (issues/normalize-llm-decision (:review/decision review))
        in-scope       (:in-scope (scope/partition-issues-by-scope review-scope (get review :review/issues [])))
        warnings-only? (warnings-only-reading? gate-blocking retry decision in-scope)]
    (cond-> retry
      (not (or warnings-only? (llm-response/well-formed-recovery? review))) (assoc :parsed-content nil))))

(defn- ^{:stratum 1} standing-warnings-only? [warnings-only? gate-blocking retry decision in-scope-issues]
  (if (:parsed-content retry)
    (warnings-only-reading? gate-blocking retry decision in-scope-issues)
    warnings-only?))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-reviewer
  "Create a Reviewer agent with optional configuration overrides.

   The Reviewer performs LLM-backed semantic code review plus deterministic
   gate validation. Falls back to gate-only review when no LLM backend
   is available.

   Options:
   - :gates       - Vector of gate implementations (default: syntax, lint, policy)
   - :strict      - If true, any gate failure causes rejection (default: false)
   - :logger      - Logger instance
   - :llm-backend - LLM client (if not provided, uses :llm-backend from context)
   - :config      - Agent configuration (model, temperature, etc.)

   Example:
     (create-reviewer)
     (create-reviewer {:llm-backend llm-client})
     (create-reviewer {:gates [(loop/syntax-gate)
                               (loop/lint-gate)]
                       :strict true})"
  [& [opts]]
  (let [logger (or (:logger opts)
                   (log/create-logger {:min-level :info :output (fn [_])}))
        default-gates [(loop/syntax-gate)
                       (gates/implementation-handoff-gate)
                       (loop/lint-gate)
                       (loop/policy-gate :security {:policies [:no-secrets]})]
        gates (get opts :gates default-gates)
        review-config (->> (merge (role-config/agent-llm-default :reviewer)
                                  (:config opts))
                           (model/apply-default-model :reviewer))
        config {:strict (get opts :strict false)}]
    (specialized/create-base-agent
     {:role :reviewer
      :system-prompt @reviewer-prompts/reviewer-system-prompt
      :config review-config
      :logger logger

      :invoke-fn
      (fn [context input]
        (let [llm-client (model/resolve-llm-client-for-role
                          :reviewer
                          (get opts :llm-backend (:llm-backend context)))
              on-chunk (:on-chunk context)
              [artifact artifact-id] (artifact/extract-artifact-and-id input)
              start-time (System/currentTimeMillis)]

          ;; Phase lifecycle: mark review entry
          (artifact/enter-review logger {:artifact-id artifact-id
                                         :gate-count (count gates)
                                         :llm? (boolean llm-client)})

          (log/info logger :reviewer :reviewer/review-start
                    {:data {:artifact-id artifact-id
                            :gate-count (count gates)
                            :llm? (boolean llm-client)}})

          (if llm-client
            ;; LLM + gates review
            (let [monitor (reviewer-prompts/create-reviewer-progress-monitor)
                  max-turns (get @reviewer-prompts/reviewer-prompt-data
                                 :prompt/max-turns
                                 reviewer-prompts/default-reviewer-max-turns)
                  ;; Mirror implementer's build-effective-system-prompt:
                  ;; append the phase-filtered standards addendum so the
                  ;; reviewer sees the rules it should be checking
                  ;; against. Empty string when no addendum is present
                  ;; (legacy callers / no rules apply to :review).
                  base-system @reviewer-prompts/reviewer-system-prompt
                  behavior-addendum (get input :task/behavior-addendum "")
                  effective-system (str base-system behavior-addendum)
                  ;; N12 §5: assemble the user-prompt within the model's
                  ;; context window, shedding the artifact's inlined file
                  ;; bodies to a context_read-able manifest before the prompt
                  ;; overflows. Without this the reviewer balloons past 200k
                  ;; on aggregated DAG integration tasks (full file contents +
                  ;; standards addendum) → CLI 'Prompt is too long' kills the
                  ;; review phase.
                  ;; Against the model the client sends, not the config's
                  ;; :model, which follows the configured backend.
                  prompt-budget (assemble-review-within-budget
                                 input effective-system (llm/client-model llm-client)
                                 (:reserve reviewer-prompts/reviewer-window))
                  user-prompt (:user-prompt prompt-budget)
                  _ (context-budget/emit-prompt-size! context :reviewer prompt-budget)
                  _ (when (:shed? prompt-budget)
                      (log/info logger :reviewer :reviewer/context-shed
                                {:data {:file-count (:file-count prompt-budget)
                                        :window (:window prompt-budget)
                                        :estimated-tokens-before (:est-full prompt-budget)
                                        :estimated-tokens-after (:est-final prompt-budget)}}))
                  session-systems (addendum/review-session-systems
                                   base-system behavior-addendum
                                   user-prompt prompt-budget)
                  split-session? (> (count session-systems) 1)
                  _ (when split-session?
                      (log/info logger :reviewer :reviewer/context-split
                                {:data {:session-count (count session-systems)
                                        :window (:window prompt-budget)
                                        :estimated-tokens-before (:est-full prompt-budget)
                                        :estimated-tokens-after (:est-final prompt-budget)}}))
                  ;; Irreducible overflow: even the base reviewer prompt plus
                  ;; the shed user prompt exceeds the window, or there is no
                  ;; compiled addendum to split. Compiled policy addenda are
                  ;; never dropped; when they are the over-budget contributor,
                  ;; `session-systems` contains one LLM session per chunk.
                  context-overflow? (empty? session-systems)
                  overflow-message (when context-overflow?
                                     (str "Reviewer prompt ~" (:est-final prompt-budget)
                                          " est tokens exceeds the model context window "
                                          (:window prompt-budget)
                                          (if (:shed? prompt-budget)
                                            " even after shedding the artifact's file bodies to a manifest and splitting policy addenda was not possible"
                                            " and has no inlined file bodies to shed")
                                          "; deterministic gates still applied"))
                  budget-usd (budget/resolve-cost-budget-usd :reviewer review-config context)
                  ;; Run the main review inside a read-only artifact session so
                  ;; the reviewer reads through the MCP context cache
                  ;; (context_read/grep/glob) instead of native tools — same
                  ;; mechanism as planner/implementer/tester. Read-only (no
                  ;; Write/Edit/Bash) so it can cheaply check reachability via
                  ;; the cache without modifying anything. with-readonly-session
                  ;; skips artifact promotion/WARN (the reviewer has no work
                  ;; product) and returns the LLM result directly. The
                  ;; retries below run the same way, over the same
                  ;; split systems so every compiled policy chunk is applied.
                  normalized (if context-overflow?
                               {:llm-error {:message overflow-message
                                            :data {:context-overflow true
                                                   :estimated-tokens (:est-final prompt-budget)
                                                   :context-window (:window prompt-budget)}}
                                :content nil :parsed-content nil :tokens 0 :cost-usd nil}
                               (invoke-reviewer-sessions
                                context llm-client user-prompt on-chunk
                                session-systems monitor budget-usd max-turns))
                  response (:response normalized)
                  content (:content normalized)]

              (log/info logger :reviewer :reviewer/llm-called
                        {:data {:success (boolean (and response (llm/success? response)))
                                :tokens (:tokens normalized)
                                :streaming? (boolean on-chunk)}})

              (let [;; Parse LLM review
                    llm-review (:parsed-content normalized)
                    parse-failure-message (llm-response/review-failure-message response content)
                    parse-failed? (nil? llm-review)
                    ;; Run deterministic gates
                    gate-feedbacks (gates/run-gates-on-artifact gates artifact context logger)
                    gate-result (gates/make-review-decision gate-feedbacks config)
                    counts (gates/calculate-gate-counts gate-feedbacks)
                    timeout-failure-message (llm-response/backend-failure-message response llm-review)
                    ;; Two timeout paths, checked at their own layers:
                    ;; (a) boundary — the LLM call errored/stream-idled before
                    ;;     producing parseable content (nil llm-review, the
                    ;;     2026-06-05 dogfood pathology): `backend-timeout-error?`
                    ;;     on the normalized result.
                    ;; (b) review-shaped — a parsed :rejected whose blocking
                    ;;     issues are ALL timeout text: 2-arg
                    ;;     `timeout-only-review?`.
                    ;; Either way the reviewer produced no real verdict — route
                    ;; to the backend-timeout (infra) path, not a synthesised
                    ;; :rejected. `backend-adaptive-timeout?` stays a separate
                    ;; log field so operators can tell the layers apart.
                    backend-adaptive-timeout? (result-boundary/backend-timeout-error? normalized)
                    timeout-only-review? (or backend-adaptive-timeout?
                                             (llm-response/timeout-only-review? llm-review gate-result))
                    backend-timeout? timeout-only-review?
                    ;; "initial" = the first-call decision/issues fed into the
                    ;; enumeration validator. Named to contrast with
                    ;; `recovered-review` below; these are already normalized,
                    ;; not literally "raw". A parse failure seeds :rejected
                    ;; with no findings only so the enumeration validator
                    ;; re-asks once; if the retry yields no usable review
                    ;; either, the parse-failure exit below reports a
                    ;; reviewer failure.
                    ;; A refused session gets no enumeration retry, which
                    ;; would ask for the same session again.
                    initial-llm-decision (cond
                                           (or backend-timeout? context-overflow?
                                               (artifact-session/session-refused? response)) nil
                                           parse-failed? :rejected
                                           llm-review (issues/normalize-llm-decision (:review/decision llm-review)))
                    ;; Resolve the task's scope once; partitioning happens
                    ;; below at both the initial-parse and enumeration-retry
                    ;; sites. Required — `effective-review-scope` raises if
                    ;; no scope can be resolved (PR #1039).
                    review-scope (scope/effective-review-scope input)

                    initial-llm-issues-raw (get llm-review :review/issues [])
                    {initial-llm-issues          :in-scope
                     initial-issues-filtered-out :out-of-scope}
                    (scope/partition-issues-by-scope review-scope initial-llm-issues-raw)

                    initial-llm-strengths (get llm-review :review/strengths [])
                    initial-llm-summary   (:review/summary llm-review)
                    initial-llm-out-of-scope (into
                                              (issues/sanitize-review-issues
                                               (get llm-review :review/out-of-scope-observations))
                                              initial-issues-filtered-out)
                    _ (when (seq initial-issues-filtered-out)
                        (log/info logger :reviewer
                                  :reviewer/scope-filter-applied
                                  (scope/filter-applied-event
                                   {:scope          review-scope
                                    :filtered-count (count initial-issues-filtered-out)
                                    :kept-count     (count initial-llm-issues)
                                    :retry-path     :initial})))

                    ;; Only a :blocking issue blocks: a rejection whose
                    ;; issues are all warnings and nits is a conditional
                    ;; approval. It is decided on the review the reviewer
                    ;; gave, and such a review gets no enumeration retry.
                    gate-blocking (:blocking-issues gate-result)
                    workdir (or (:execution/worktree-path context) (:worktree-path context))
                    warnings-only? (warnings-only-reading?
                                    gate-blocking normalized initial-llm-decision initial-llm-issues)

                    ;; EVIDENCE GATE: the review of a spec's whole change
                    ;; cites evidence for each acceptance criterion. An
                    ;; approval whose evidence does not hold is asked for
                    ;; again once, in the enumeration retry's slot (that
                    ;; retry follows a rejection, this one an approval). The
                    ;; retry's review stands if the first review's would:
                    ;; one that rejects with only warnings and nits is a
                    ;; conditional approval. Gate blockers reject the change
                    ;; whatever its evidence.
                    initial-evidence-findings
                    (when (empty? gate-blocking)
                      (evidence-gate/findings
                       input artifact llm-review
                       (llm-response/supported-decision
                        warnings-only? initial-llm-decision initial-llm-issues)
                       workdir))

                    ;; ENUMERATION VALIDATOR: a rejection without enumerated
                    ;; :blocking findings is malformed — the implementer
                    ;; cannot act on it, and silent "rejected but listed
                    ;; nothing" reviews drove the 2026-05-27 dogfood
                    ;; review-redirect churn. Re-run the reviewer ONCE with an
                    ;; enumeration-retry prompt; use the recovered review iff
                    ;; it now lists blockers OR corrects to a non-rejection.
                    ;; Otherwise the initial rejection stands as-is.
                    retry (cond
                            (and (not warnings-only?)
                                 (llm-response/enumeration-retry?
                                  initial-llm-decision initial-llm-issues gate-blocking))
                            (do (log/info logger :reviewer
                                          :reviewer/enumeration-retry
                                          {:data {:initial-decision    initial-llm-decision
                                                  :initial-issue-count (count initial-llm-issues)
                                                  :gate-blocking-count (count gate-blocking)}})
                                (llm-response/only-well-formed
                                 (recover-review-across-sessions
                                  context llm-client session-systems on-chunk
                                  (reviewer-prompts/enumeration-retry-prompt user-prompt content)
                                  budget-usd)))

                            initial-evidence-findings
                            (do (log/info logger :reviewer
                                          :reviewer/criteria-evidence-retry
                                          {:data {:finding-count (count initial-evidence-findings)}})
                                (usable-evidence-retry
                                 review-scope gate-blocking
                                 (recover-review-across-sessions
                                  context llm-client session-systems on-chunk
                                  (reviewer-prompts/evidence-retry-prompt
                                   user-prompt content initial-evidence-findings)
                                  budget-usd))))
                    recovered-review (:parsed-content retry)
                    ;; The retry spent tokens whether or not its review is
                    ;; used, so every exit below reports both calls.
                    {:keys [tokens cost-usd] :as spent} (usage/total [normalized retry])
                    normalized (merge-retry-record normalized spent retry)
                    ;; When recovery succeeds, the first call's parse failure
                    ;; no longer represents the agent's verdict — clearing
                    ;; this keeps the recovered review off the parse-failure
                    ;; exit.
                    parse-failed? (and parse-failed? (nil? recovered-review))
                    llm-decision  (if recovered-review
                                    (issues/normalize-llm-decision (:review/decision recovered-review))
                                    initial-llm-decision)
                    recovered-llm-issues-raw (when recovered-review
                                               (get recovered-review :review/issues []))
                    {recovered-llm-issues          :in-scope
                     recovered-issues-filtered-out :out-of-scope}
                    (scope/partition-issues-by-scope review-scope (or recovered-llm-issues-raw []))
                    _ (when (and recovered-review
                                 (seq recovered-issues-filtered-out))
                        (log/info logger :reviewer
                                  :reviewer/scope-filter-applied
                                  (scope/filter-applied-event
                                   {:scope          review-scope
                                    :filtered-count (count recovered-issues-filtered-out)
                                    :kept-count     (count recovered-llm-issues)
                                    :retry-path     :recovered})))
                    llm-issues    (if recovered-review
                                    recovered-llm-issues
                                    initial-llm-issues)
                    llm-strengths (if recovered-review
                                    (get recovered-review :review/strengths [])
                                    initial-llm-strengths)
                    llm-summary   (if recovered-review
                                    (:review/summary recovered-review)
                                    initial-llm-summary)
                    llm-out-of-scope (if recovered-review
                                       (into
                                        (issues/sanitize-review-issues
                                         (get recovered-review :review/out-of-scope-observations))
                                        recovered-issues-filtered-out)
                                       initial-llm-out-of-scope)

                    ;; A retried review is read as the first one is: one that
                    ;; rejects with only warnings and nits is a conditional
                    ;; approval.
                    read-warnings-only? (standing-warnings-only? warnings-only? gate-blocking retry llm-decision llm-issues)
                    llm-supported-decision (llm-response/supported-decision
                                            read-warnings-only? llm-decision llm-issues)
                    evidence-findings (when (empty? gate-blocking)
                                        (evidence-gate/findings
                                         input artifact (or recovered-review llm-review)
                                         llm-supported-decision workdir))
                    ;; The findings join the review's issues, which are the
                    ;; repair feedback the implementer is given.
                    review-issues (into (vec llm-issues) (evidence-gate/blocking-issues evidence-findings))
                    supported-decision (if evidence-findings
                                         :changes-requested
                                         llm-supported-decision)

                    ;; Merge decisions: gates can override LLM
                    final-decision (if supported-decision
                                     (gates/merge-gate-overrides supported-decision (:decision gate-result) config)
                                     (:decision gate-result))

                    all-blocking (into (vec gate-blocking) (issues/llm-issues->blocking-strings review-issues))
                    all-warnings (into (vec (:warnings gate-result))
                                       (issues/llm-issues->warning-strings llm-issues))

                    ;; Merge recommendations
                    llm-recs (issues/llm-issues->recommendations llm-issues)

                    ;; Build summary
                    summary (or llm-summary
                                (gates/generate-summary final-decision gate-feedbacks))

                    review (cond-> (artifact/build-review-artifact
                                    gate-feedbacks final-decision all-blocking all-warnings
                                    artifact-id counts
                                    :issues review-issues
                                    :strengths llm-strengths
                                    :summary summary
                                    :out-of-scope-observations llm-out-of-scope)
                             (seq llm-recs) (update :review/recommendations
                                                    (fn [existing] (into (or existing []) llm-recs))))

                    duration (- (System/currentTimeMillis) start-time)]

                ;; §7.7.2 explicit answers: recorded peg answers (and the
                ;; lost-vs-unanswered answer-log marker) ride the review
                ;; result on EVERY branch — a timed-out review may still
                ;; have answered pegs before stalling, and that
                ;; consultation must not be ledgered as unanswered.
                (cond->
                 (cond
                   context-overflow?
                   (artifact/context-overflow-error-result
                    logger normalized gate-result counts duration overflow-message)

                   backend-timeout?
                   (artifact/timeout-only-error-result
                    logger normalized llm-review gate-result counts duration tokens cost-usd
                    timeout-failure-message)

                   parse-failed?
                   (artifact/parse-failure-error-result
                    logger normalized gate-result counts duration tokens cost-usd
                    parse-failure-message)

                   :else
                   (do
                    ;; Observability — when the deterministic gates flip
                    ;; the LLM's verdict, the operator needs to know
                    ;; which gate(s) caused it. Without this, the
                    ;; downstream workflow gate just fails opaquely.
                    ;; The 2026-05-18 agent-stream-watchdog dogfood
                    ;; surfaced LLM :approved → final :rejected with no
                    ;; signal in the event log about which internal gate
                    ;; produced the override.
                     (let [failing-gate-ids (->> gate-feedbacks
                                                 (remove :passed?)
                                                 (mapv :gate-id))
                           gate-overrode-llm? (and (some? supported-decision)
                                                   (not= supported-decision final-decision))]
                       (log/info logger :reviewer :reviewer/review-complete
                                 {:data {:decision final-decision
                                         :llm-decision llm-decision
                                         :supported-decision supported-decision
                                         :timeout-only-review? timeout-only-review?
                                         :backend-adaptive-timeout? backend-adaptive-timeout?
                                         :gates-passed (:passed counts)
                                         :gates-failed (:failed counts)
                                         :failing-gate-ids failing-gate-ids
                                         :gate-overrode-llm? gate-overrode-llm?
                                         :llm-issues (count llm-issues)
                                         :criteria-evidence-findings (count evidence-findings)
                                         :duration-ms duration}})
                       (when gate-overrode-llm?
                         (log/warn logger :reviewer :reviewer/gate-overrode-llm
                                   {:data {:llm-decision llm-decision
                                           :final-decision final-decision
                                           :failing-gate-ids failing-gate-ids
                                           :artifact-id artifact-id}})))

                    ;; Phase lifecycle: mark review exit with decision
                     (artifact/leave-review logger {:review/decision final-decision
                                                    :duration-ms duration
                                                    :gates-passed (:passed counts)
                                                    :gates-failed (:failed counts)
                                                    :llm? true})

                     (artifact/build-review-result review counts duration tokens spent)))
                  (some? (:codex-answers normalized))
                  (assoc :codex-answers (:codex-answers normalized))
                  (some? (:codex-answer-log normalized))
                  (assoc :codex-answer-log (:codex-answer-log normalized)))))

            ;; No LLM — gate-only fallback
            (let [gate-feedbacks (gates/run-gates-on-artifact gates artifact context logger)
                  {:keys [decision blocking-issues warnings]} (gates/make-review-decision gate-feedbacks config)
                  counts (gates/calculate-gate-counts gate-feedbacks)
                  review (artifact/build-review-artifact gate-feedbacks decision blocking-issues warnings artifact-id counts)
                  duration (- (System/currentTimeMillis) start-time)]

              (log/info logger :reviewer :reviewer/review-complete
                        {:data {:decision decision
                                :gates-passed (:passed counts)
                                :gates-failed (:failed counts)
                                :duration-ms duration
                                :mode :gate-only}})

              ;; Phase lifecycle: mark review exit with decision
              (artifact/leave-review logger {:review/decision decision
                                             :duration-ms duration
                                             :gates-passed (:passed counts)
                                             :gates-failed (:failed counts)
                                             :llm? false})

              (artifact/build-review-result review counts duration 0)))))

      :validate-fn artifact/validate-review-artifact

      :repair-fn artifact/repair-review-artifact})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a reviewer with default gates (gate-only mode)
  (def reviewer (create-reviewer))

  ;; Create a reviewer with LLM backend
  #_(def llm-reviewer (create-reviewer {:llm-backend llm-client}))

  ;; Create a reviewer with custom gates
  (def strict-reviewer (create-reviewer {:gates [(loop/syntax-gate)
                                                 (loop/lint-gate)
                                                 (loop/policy-gate :security {:policies [:no-secrets :no-todos]})]
                                         :strict true}))

  ;; Invoke via protocol (works because FunctionalAgent implements Agent)
  (require '[ai.miniforge.agent.interface :as agent])
  (agent/invoke reviewer
                {:task/description "Review this code"
                 :task/artifact {:code/id (random-uuid)
                                 :code/files [{:path "src/example.clj"
                                               :content "(ns example)\n(defn hello [] \"world\")"
                                               :action :create}]}}
                {})

  ;; Check review result (bind result from invoke call above)
  #_(approved? (:artifact result))
  #_(get-issues (:artifact result))
  #_(get-strengths (:artifact result))
  #_(get-recommendations (:artifact result))

  ;; Validate a review artifact
  (artifact/validate-review-artifact
   {:review/id (random-uuid)
    :review/decision :approved
    :review/gate-results []
    :review/summary "All checks passed"
    :review/gates-passed 3
    :review/gates-failed 0
    :review/gates-total 3})

  :leave-this-here)
