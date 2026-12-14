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
(ns ai.miniforge.agent.planner.session
  "The planner's LLM sessions: the main turn, the submission-only retry
   for a turn that wrote a plan but did not submit it, and reading the
   plan from either."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.planner.plan :as planner-plan]
   [ai.miniforge.agent.planner.prompt :as planner-prompt]
   [ai.miniforge.agent.prompts :as prompts]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.submission-recovery :as submission-recovery]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} existing-files->cache-map
  "Build the artifact-session context cache map from existing files."
  [existing-files]
  (into {}
        (map (fn [{:keys [path content]}]
               [path content]))
        existing-files))

(defn- ^{:stratum 0} planner-response-content
  "Return the best available content payload for plan extraction."
  [llm-response]
  (or (llm/get-content llm-response)
      (get (llm/get-error llm-response) :stdout)
      ""))

(defn ^{:stratum 0} planner-submission-retry?
  "True when a planner turn produced useful plan prose but delivered NO
   artifact (neither `.miniforge/plan.edn` nor a parseable final-message EDN
   fence), so a short submission-only retry can recover the plan that already
   exists in the agent's output.

   Fires in TWO cases:
   (a) SUCCESS-but-no-artifact — the planner ended cleanly with prose-only
       narration and never wrote the file. This was the intermittent dogfood
       failure: the plan was reasoned out (it's in `response-content`) but no
       submission channel produced a file, so the phase failed despite a good
       plan. Previously NO retry fired here because the turn was a success.
   (b) Recoverable ERROR — an adaptive_timeout / cli_error that still left
       useful stdout to retry from (the original trigger).

   In both cases the recovery turn re-submits using `response-content` as the
   prior plan text."
  [llm-response submitted-plan parsed-plan response-content]
  ;; Delegates to the agent-agnostic predicate (single source of truth for the
  ;; success-vs-error retry trigger, now shared with the implementer et al.).
  (submission-recovery/submission-retry? llm-response submitted-plan
                                         parsed-plan response-content))

(def ^{:stratum 0} ^:private planner-disallowed-tools
  "Native Claude Code tools the planner MUST NOT call.

   Rationale (iteration 5 + 6 dogfood evidence): the planner had access
   to Read/Bash/Grep/Glob/Agent and used them exclusively — 140+ tool
   calls across two iterations, zero plan artifacts produced. The MCP
   context cache (context_read/context_grep/context_glob) — which the
   explore phase pre-populates with the scoped files the planner
   actually needs — was consulted once in 140 tool calls.

   Forcing the MCP path achieves two things:
     1. The planner works off a curated, pre-loaded file set instead
        of flailing through the whole filesystem. Fewer noisy reads,
        faster convergence.
     2. Cache-miss events land in the session :context-misses file,
        so we learn what the planner actually wanted that the explore
        phase didn't provide. Signal the context-quality theme needs.

   Write stays allowed — that's the container-promotion submission
   path (.miniforge/plan.edn, landed in GROUP 1). WebSearch/WebFetch
   are NOT in this list because disallowing them without a cached MCP
   replacement would regress capability; they ship with GROUP 2B /
   2c of the planner-convergence spec.

   Matches the role-scoped disallow-list pattern tester.clj uses."
  ["Read" "Bash" "Grep" "Glob" "Agent" "LS"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} normalize-planner-result
  [response worktree-artifacts artifact]
  (result-boundary/normalize-llm-result
   {:role :plan
    :response response
    :worktree-artifacts worktree-artifacts
    :artifact artifact
    :content-fn planner-response-content
    :parse-response planner-plan/parse-plan-response}))

(defn- ^{:stratum 1} planner-retry-mcp-opts
  "Build the planner's submission-retry session opts from a fresh session.
   Turn cap + progress-monitor come from planner.edn; disallowed-tools
   match the main planner turn so the retry enforces the same policy pack.
   The model comes from the client, as on the main turn."
  [config context session]
  (let [prompt-data     @planner-prompt/planner-prompt-data
        budget-usd      (budget/resolve-cost-budget-usd :planner config context)
        retry-max-turns (get prompt-data :prompt/submission-retry-max-turns)
        retry-monitor   (prompts/load-progress-monitor
                         prompt-data :prompt/submission-retry-monitor)]
    (cond-> (artifact-session/session->mcp-opts session budget-usd retry-max-turns)
      true (assoc :disallowed-tools planner-disallowed-tools
                  :progress-monitor retry-monitor)
      (:workdir session) (assoc :workdir (:workdir session)))))

(defn ^{:stratum 1} parsed-plan-or-anomaly
  "Return the first non-nil plan from `submitted` then `parsed`, else
   a `:fault` anomaly describing the EDN parse miss.

   This is the canonical, anomaly-returning entry point for the
   plan-extraction step. The boundary site inside
   `create-planner` inlines `response/throw-anomaly!` with
   `:anomalies.agent/invoke-failed` when an anomaly is observed,
   preserving the legacy slingshot contract for callers that try+ on
   the agent taxonomy."
  [submitted parsed llm-response]
  (or submitted
      parsed
      (let [content     (planner-response-content llm-response)
            stop-reason (:stop-reason llm-response)
            num-turns   (:num-turns llm-response)]
        (anomaly/anomaly :fault
                         "Plan generation failed: EDN parse did not succeed"
                         (cond-> {:phase :plan
                                  :parse-result nil
                                  :llm-content-length (count content)
                                  :llm-content-preview (subs content 0 (min 500 (count content)))}
                           stop-reason (assoc :stop-reason stop-reason)
                           num-turns   (assoc :num-turns num-turns))))))

(defn ^{:stratum 1} invoke-planner-session
  "Session body for the planner: build mcp-opts, call LLM.

   The request names no model: `llm-client` already carries the planner's
   model for its own backend (`model/resolve-llm-client-for-role`), or none
   so the backend's default applies. A model computed here from the
   configured backend would reach a client the run put on another backend.

   `effective-system` is the base planner prompt with the phase-filtered
   policy addendum appended by the caller (mirrors reviewer / releaser /
   implementer wiring so the planner sees the same compiled standards
   pack)."
  [session llm-client user-prompt effective-system config context on-chunk existing-files]
  (when (seq existing-files)
    (artifact-session/write-context-cache-for-session!
     session
     (existing-files->cache-map existing-files)))
  (let [budget-usd (budget/resolve-cost-budget-usd :planner config context)
        ;; Turn cap: read from prompt EDN (:prompt/max-turns) with a safe
        ;; fallback. 80 was observed empirically as the smallest value that
        ;; doesn't cut Opus off mid-exploration on event-log-tool-visibility-
        ;; sized specs (2026-04-18 dogfood). OPSV-converged target — see
        ;; work/n07-opsv-agent-budgets.spec.edn.
        max-turns (get @planner-prompt/planner-prompt-data :prompt/max-turns 80)
        ;; Thread the session workdir into the LLM request so the Claude
        ;; subprocess is spawned inside the task worktree. Without this,
        ;; Write(".miniforge/plan.edn") resolves to the miniforge repo
        ;; root — observed iter 17, where Claude Code then refused to
        ;; overwrite a stale plan.edn left over from an earlier run:
        ;;   <tool_use_error>File has not been read yet. Read it first
        ;;    before writing to it.</tool_use_error>
        ;; The implementer threads :workdir the same way.
        mcp-opts (cond-> (artifact-session/session->mcp-opts session budget-usd max-turns)
                   true (assoc :disallowed-tools planner-disallowed-tools
                               :progress-monitor (planner-prompt/create-planner-progress-monitor))
                   (:workdir session) (assoc :workdir (:workdir session)))]
    ;; Carry the role disallow-list into the Cursor backend's permission
    ;; allowlist (Claude/Codex honor :disallowed-tools per-invocation), or
    ;; return the refusal when it cannot be installed.
    (or (artifact-session/cursor-allowlist-refusal session llm-client planner-disallowed-tools)
        (if on-chunk
          (llm/chat-stream llm-client user-prompt on-chunk
                           (merge {:system effective-system} mcp-opts))
          (llm/chat llm-client user-prompt
                    (merge {:system effective-system} mcp-opts))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover-submitted-plan
  "Retry planner submission once when analysis exists but the final submission
   did not land, via the shared agent-agnostic runner. Returns
   {:llm-response ... :submitted-plan ... :parsed-plan ...} plus the
   retry session's §7.7.2 answer channel (:codex-answers
   :codex-answer-log) and §7.4.2 :context-reads — the retry runs its own
   session with its own answers.edn and context-reads.edn, and what it
   recorded there are observations the caller must merge with the
   primary session's."
  [llm-client spec-text effective-system config context on-chunk prior-content]
  (let [{:keys [llm-result artifact worktree-artifacts
                context-reads codex-answers codex-answer-log]}
        (submission-recovery/run-recovery-session
         {:context          context
          :llm-client       llm-client
          :on-chunk         on-chunk
          :effective-system effective-system
          :retry-prompt     (planner-prompt/submission-retry-prompt spec-text prior-content)
          :mcp-opts-fn      (partial planner-retry-mcp-opts config context)})
        normalized     (normalize-planner-result llm-result worktree-artifacts artifact)
        submitted-plan (:structured-artifact normalized)
        parsed-plan    (when-not submitted-plan
                         (:parsed-content normalized))]
    {:llm-response     llm-result
     :normalized       normalized
     :submitted-plan   submitted-plan
     :parsed-plan      parsed-plan
     :context-reads    context-reads
     :codex-answers    codex-answers
     :codex-answer-log codex-answer-log}))
