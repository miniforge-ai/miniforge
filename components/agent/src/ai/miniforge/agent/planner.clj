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
(ns ai.miniforge.agent.planner
  "Planner agent implementation.
   Analyzes specifications and creates detailed implementation plans."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.planner.budget :as planner-budget]
   [ai.miniforge.agent.planner.plan :as planner-plan]
   [ai.miniforge.agent.planner.prompt :as planner-prompt]
   [ai.miniforge.agent.planner.session :as planner-session]
   [ai.miniforge.agent.prompts :as prompts]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.role-config :as role-config]
   [ai.miniforge.agent.specialized :as specialized]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

;; System Prompt - loaded from resources/prompts/planner.edn
(def ^{:stratum 0} planner-system-prompt
  "System prompt for the planner agent.
   Loaded from EDN resource for configurability."
  (delay (prompts/load-prompt :planner)))

(defn- ^{:stratum 0} emit-prompt-size!
  "Emit an :agent/prompt-size workflow event recording the planner's
   pre-flight budget (N12 §3) so estimate-vs-window is visible/queryable —
   the logger isn't surfaced in headless runs. Safe no-op without a stream."
  [context budget]
  (when-let [stream (or (:event-stream context) (:execution/event-stream context))]
    (when-let [wf-id (or (:execution/id context) (:workflow/id context))]
      (try
        (es/publish!
         stream
         (-> (es/create-envelope stream :agent/prompt-size wf-id
                                 (str "planner prompt ~" (:est-full budget)
                                      " est tokens / window " (:window budget)
                                      (when (:shed? budget) " (shed to manifest)")))
             (assoc :agent/id :planner
                    :prompt/estimated-input-tokens (:est-full budget)
                    :prompt/context-window (:window budget)
                    :prompt/reserve (:reserve budget)
                    :prompt/reserve-clamped? (:reserve-clamped? budget)
                    :prompt/effective-window (:effective-window budget)
                    :prompt/inline-cap (:inline-cap budget)
                    :prompt/shed? (:shed? budget)
                    :prompt/estimated-after-shed (:est-final budget)
                    :prompt/file-count (:file-count budget))))
        (catch Exception _ nil)))))

(defn ^{:stratum 0} spec->text
  "Convert a spec to text for the LLM."
  [spec]
  (if (map? spec)
    (or (:description spec)
        (:spec/content spec)
        (:content spec)
        (pr-str spec))
    (str spec)))

(defn- ^{:stratum 0} planner-log-data
  "Build planner invocation telemetry data."
  [llm-response on-chunk normalized]
  (let [plan-source (case (:artifact-source normalized)
                      :worktree-metadata :worktree
                      :mcp :mcp-artifact
                      :final-message)]
    (cond-> {:success (llm/success? llm-response)
             :tokens (get llm-response :tokens 0)
             :streaming? (boolean on-chunk)
             :plan-source plan-source}
      (:stop-reason llm-response)
      (assoc :stop-reason (:stop-reason llm-response))

      (:num-turns llm-response)
      (assoc :num-turns (:num-turns llm-response)))))

(defn- ^{:stratum 0} require-llm-client-or-anomaly
  "Return `llm-client` when truthy, else an `:invalid-input` anomaly
   describing the missing planner backend.

   Anomaly-returning sibling of the legacy boundary throw at the
   `:invoke-fn` no-LLM-backend branch. Private — tests reach it via
   `#'planner/require-llm-client-or-anomaly`. The boundary inlines a
   slingshot throw at `:anomalies.agent/llm-error` so external try+
   callers continue to observe the agent-error category they depend
   on."
  [llm-client]
  (or llm-client
      (anomaly/anomaly :invalid-input
                       "No LLM backend provided for planner agent"
                       {:phase :plan})))

(defn- ^{:stratum 0} anomaly->response-error
  "Convert an expected planner anomaly into the canonical agent error response."
  ([category anom]
   (anomaly->response-error category anom {}))
  ([category anom {:keys [data tokens metrics]}]
   (response/error
    (:anomaly/message anom)
    (cond-> {:data (merge {:anomaly/category category
                           :anomaly/type (:anomaly/type anom)}
                          (:anomaly/data anom)
                          data)}
      tokens (assoc :tokens tokens)
      metrics (assoc :metrics metrics)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-planner
  "Create a Planner agent with optional configuration overrides.

   Options:
   - :config - Agent configuration (model, temperature, etc.)
   - :logger - Logger instance
   - :llm-backend - LLM client (if not provided, uses :llm-backend from context)

   Example:
     (create-planner)
     (create-planner {:config {:model \"claude-opus-4-6\"}})"
  [& [opts]]
  (let [logger (or (:logger opts)
                   (log/create-logger {:min-level :info :output (fn [_])}))
        config (->> (merge (role-config/agent-llm-default :planner)
                           (:config opts))
                    (model/apply-default-model :planner)
                    (budget/apply-default-budget :planner))]
    (specialized/create-base-agent
     {:role :planner
      :system-prompt @planner-system-prompt
      :config config
      :logger logger

      :invoke-fn
      (fn [context input]
        (let [resolved-client (model/resolve-llm-client-for-role
                               :planner (get opts :llm-backend (:llm-backend context)))
              client-or-anom  (require-llm-client-or-anomaly resolved-client)]
          (if (anomaly/anomaly? client-or-anom)
            (anomaly->response-error :anomalies.agent/llm-error client-or-anom)
            (let [llm-client client-or-anom
                  on-chunk (:on-chunk context)
                  spec-text (spec->text input)
                  existing-files (:task/existing-files input)
                  effective-system (str @planner-system-prompt
                                        (get input :task/behavior-addendum ""))
                  ;; Budget against the model the client sends; the agent
                  ;; config's :model follows the configured backend, which
                  ;; the run may have replaced.
                  budget (planner-budget/assemble-within-budget
                          spec-text existing-files effective-system
                          (llm/client-model llm-client)
                          (get @planner-prompt/planner-prompt-data :prompt/context-window-reserve-tokens 50000))
                  user-prompt (:user-prompt budget)]
              (emit-prompt-size! context budget)
              (when (:shed? budget)
                (log/info logger :planner :planner/context-shed
                          {:data {:file-count (:file-count budget)
                                  :window (:window budget)
                                  :estimated-tokens-before (:est-full budget)
                                  :estimated-tokens-after (:est-final budget)}}))
              ;; Irreducible overflow: bail pre-flight (no LLM call) rather than
              ;; pay for a request the model will reject. N12 §5.4-5.5.
              (if (:over-after-shed? budget)
                (anomaly->response-error
                 :anomalies.agent/invoke-failed
                 (anomaly/anomaly
                  :fault
                  (if (:shed? budget)
                    "Planner prompt exceeds the model's context window even after shedding inlined file bodies to a manifest"
                    "Planner prompt (spec + system) exceeds the model's context window; no inlined files to shed")
                  {:context-overflow true
                   :estimated-tokens (:est-final budget)
                   :context-window (:window budget)
                   :tokens 0}))
                (let [{:keys [llm-result artifact worktree-artifacts context-misses
                              context-reads codex-answers codex-answer-log]}
                  (artifact-session/with-session context
                    #(planner-session/invoke-planner-session % llm-client user-prompt
                                             effective-system config context
                                             on-chunk existing-files))
                  llm-response llm-result
                  normalized (planner-session/normalize-planner-result llm-response worktree-artifacts artifact)
                  submitted-plan (:structured-artifact normalized)
                  response-content (:content normalized)
                  parsed-plan (when-not submitted-plan
                                (:parsed-content normalized))
                  retry-result (when (planner-session/planner-submission-retry? llm-response
                                                                submitted-plan
                                                                parsed-plan
                                                                response-content)
                                 (log/info logger :planner :planner/submission-retry
                                           {:data {:reason :missing-plan-submission
                                                   :llm-success? (llm/success? llm-response)
                                                   :content-length (count response-content)}})
                                 (planner-session/recover-submitted-plan llm-client spec-text
                                                         effective-system
                                                         config context on-chunk
                                                         response-content))
                  final-llm-response   (or (:llm-response retry-result) llm-response)
                  final-normalized     (or (:normalized retry-result) normalized)
                  final-submitted-plan (or (:submitted-plan retry-result) submitted-plan)
                  final-parsed-plan    (or (:parsed-plan retry-result) parsed-plan)
                  retry-tokens         (if (identical? final-llm-response llm-response)
                                         0
                                         (get final-llm-response :tokens 0))
                  tokens               (+ (get llm-response :tokens 0) retry-tokens)]
              (when (seq context-misses)
                (log/info logger :planner :planner/context-cache-misses
                          {:data {:miss-count (count context-misses)
                                  :misses context-misses}}))
              (log/info logger :planner :planner/llm-called
                        {:data (planner-log-data final-llm-response on-chunk final-normalized)})
              ;; Container-promotion preempts CLI error classification:
              ;; if the agent wrote a valid plan.edn into the worktree,
              ;; or submitted a plan through the MCP artifact path,
              ;; that IS the submission and we honor it regardless of
              ;; whether Claude CLI emitted a clean result event
              ;; afterwards. Iter 18 hit a stream-idle timeout AFTER a
              ;; successful Write — the plan existed, but the old
              ;; success-branch-only logic ignored it because the LLM
              ;; response was classified as failure.
              (cond->
               (if (result-boundary/usable-content? final-normalized)
                (let [stop-reason (:stop-reason final-llm-response)
                      num-turns   (:num-turns final-llm-response)
                      plan-or-anom (planner-session/parsed-plan-or-anomaly final-submitted-plan
                                                           final-parsed-plan
                                                           final-llm-response)]
                  (if (anomaly/anomaly? plan-or-anom)
                    ;; Carry the spent-token count into the anomaly data so the
                    ;; failure path still reports cost. A failed plan turn still
                    ;; SPENT tokens; dropping them made summaries read $0.0000.
                    (anomaly->response-error
                     :anomalies.agent/invoke-failed
                     plan-or-anom
                     {:data {:tokens tokens}
                      :tokens tokens})
                    (let [plan-final (planner-plan/finalize-plan plan-or-anom)]
                      ;; Check for already-satisfied response
                      (if (= :already-satisfied (:plan/status plan-final))
                        (let [criteria (get input :spec/acceptance-criteria
                                           (get input :acceptance-criteria []))
                              validation (planner-plan/validate-already-satisfied plan-final criteria)]
                          (if (:valid? validation)
                            (let [output {:plan/id (random-uuid)
                                          :plan/name "already-satisfied"
                                          :plan/tasks []
                                          :plan/summary (:plan/summary plan-final)
                                          :plan/evidence (get plan-final :plan/evidence [])}]
                              (assoc (response/success output {:tokens tokens})
                                     :status :already-satisfied))
                            ;; Reject false already-satisfied — force planning
                            (do
                              (log/info logger :planner :planner/already-satisfied-rejected
                                        {:data {:reason (:reason validation)}})
                              (response/error (str "Already-satisfied claim rejected: "
                                                   (:reason validation))
                                              {:tokens tokens
                                               :metrics {:tokens tokens}}))))
                        (response/success plan-final
                                          {:tokens tokens
                                           :metrics (cond-> {:tasks-created (count (:plan/tasks plan-final))
                                                             :complexity (:plan/estimated-complexity plan-final)
                                                         :tokens tokens}
                                                  stop-reason (assoc :stop-reason stop-reason)
                                                  num-turns   (assoc :num-turns num-turns))})))))
                ;; LLM call failed — preserve the full llm-error shape
                ;; into :data so the phase-completed event carries
                ;; :type (e.g. "cli_error" / "adaptive_timeout"),
                ;; :stderr / :stdout / :timeout / :exit-code for
                ;; post-mortem. Iters 11-12 lost this context and
                ;; produced undiagnosable \"Unknown error\" / bare
                ;; \"Process timed out\" phase errors.
                (result-boundary/error-response final-normalized "LLM call failed"))
               ;; §7.7.2 explicit answers: recorded peg answers (and the
               ;; lost-vs-unanswered answer-log marker) ride the planner
               ;; result so plan.clj can hand them to the consultation
               ;; summary. some?-not-seq — same reasoning as the
               ;; implementer's threading. The submission retry runs its
               ;; own session: its answers append AFTER the primary log
               ;; (last-recording-wins includes an answer revised during
               ;; the retry) and a torn log in either session wins the
               ;; marker.
               ;; §7.4.2: a pin read in either session counts; absent from both stays absent (unknown).
               (or (some? context-reads)
                   (some? (:context-reads retry-result)))
               (assoc :context-reads
                      (vec (concat context-reads (:context-reads retry-result))))
               (or (some? codex-answers)
                   (some? (:codex-answers retry-result)))
               (assoc :codex-answers
                      (vec (concat codex-answers (:codex-answers retry-result))))
               (or (some? codex-answer-log)
                   (some? (:codex-answer-log retry-result)))
               (assoc :codex-answer-log
                      (artifact-session/merge-answer-logs
                       (keep identity [codex-answer-log
                                       (:codex-answer-log retry-result)])))
               ;; A session that reported no usage makes `tokens` a lower
               ;; bound, not a measurement, whichever path the result took.
               (some :usage-unavailable? [normalized (:normalized retry-result)])
               (assoc-in [:metrics :usage-unavailable?] true))))))))

      :validate-fn planner-plan/validate-plan

      :repair-fn planner-plan/repair-plan})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a planner
  (def planner (create-planner))

  ;; Invoke with a specification
  (specialized/invoke planner
               {:codebase {:has-tests? true}}
               "As a user, I want to log in with my email so that I can access my account.")
  ;; => {:status :success, :output {:plan/id ..., :plan/tasks [...], ...}}

  :leave-this-here)
