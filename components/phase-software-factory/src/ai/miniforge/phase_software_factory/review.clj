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
(ns ai.miniforge.phase-software-factory.review
  "Review phase interceptor.

   Performs code review and quality checks.
   Agent: :reviewer
   Default gates: [:review-approved :quality-check]"
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.interface.gate :as phase-gate]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.codex-pin :as codex-pin]
   [ai.miniforge.phase-software-factory.gap-wiring :as gap-wiring]
   [ai.miniforge.phase-software-factory.phase-config :as phase-config]
   [ai.miniforge.phase-software-factory.phase-handoff :as phase-handoff]
   [ai.miniforge.phase-software-factory.knowledge-helpers :as kb-helpers]
   [ai.miniforge.phase-software-factory.phase-terminal :as phase-terminal]
   [ai.miniforge.phase-software-factory.review-convergence :as conv]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.knowledge.interface :as knowledge]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

;; Phase config — convergence decision logic lives in the review-convergence ns
(def ^{:stratum 0} default-config
  "Phase defaults loaded from config/phase/defaults.edn."
  (phase-config/defaults-for :review))

(defn- ^{:stratum 0} record-warning-cycle-count
  "Persist the warning-only cycle count at [:execution :review-warning-only-cycles].
   Survives phase re-entries because it lives on :execution, not :phase."
  [ctx count]
  (assoc-in ctx [:execution :review-warning-only-cycles] count))

;; Interceptor implementation
(defn- ^{:stratum 0} create-streaming-callback
  "Create a streaming callback for agent output if event-stream is available."
  [ctx phase-name]
  (phase/create-streaming-callback ctx phase-name))

(defn- ^{:stratum 0} rehydrate-from-paths
  "Reconstitute `:code/files` for an outer-artifact that was persisted as
   paths-only metadata by `lightweight-curated-artifact`.

   The implement phase boundary commits dirty work onto the task branch
   immediately after `leave-implement`, so by the time review runs the
   worktree is clean at HEAD and `git status --porcelain` reports
   nothing — the prior fallback (`collect-written-files (empty-snapshot)
   worktree-path`) returned an empty `:code/files` and the reviewer
   reported 'no files were created in the worktree' even though the
   committed branch had everything (observed: codex/event-log-tool-
   visibility dogfood, 2026-05-04). Reading the recorded paths off disk
   is cheap, deterministic, and avoids re-running git plumbing."
  [outer-artifact worktree-path]
  (when-let [paths (and outer-artifact
                        worktree-path
                        (seq (:code/file-paths outer-artifact)))]
    (let [files (try
                  (agent/rehydrate-files worktree-path paths
                                         (:code/file-actions outer-artifact))
                  (catch Exception _ nil))]
      (when (seq files)
        (assoc outer-artifact :code/files files)))))

(defn- ^{:stratum 0} changed-file-paths
  "The distinct paths of the files implement changed: those `:code/files`
   carries and those `:code/file-paths` records (a rehydrated artifact has
   both). Review filters its rules by them."
  [artifact]
  (into [] (distinct) (concat (keep :path (:code/files artifact))
                              (:code/file-paths artifact))))

(defn- ^{:stratum 0} build-verify-review-input
  "Build a stable verify summary for the reviewer prompt from the full verify phase result."
  [verify-phase-result]
  (when verify-phase-result
    {:phase/status (get verify-phase-result :status)
     :result/status (get-in verify-phase-result [:result :status])
     :summary (or (get-in verify-phase-result [:result :summary])
                  (get-in verify-phase-result [:result :output :summary]))
     :metrics (get verify-phase-result :metrics
                   (get-in verify-phase-result [:result :metrics]))}))

(defn- ^{:stratum 0} attach-stagnated-anomaly
  "Phase 2b: attach the stagnation anomaly to the phase result so the
   workflow runner / evidence bundle can report what didn't move.
   No more :stagnated? flag bit on the result — the FSM reads the
   verdict directly."
  [ctx fingerprint-history]
  (let [msg (messages/t :review/stagnation)]
    (assoc-in ctx [:phase :error]
              (anomaly/sub-anomaly
               :exhausted
               :anomalies.review/stagnation
               msg
               {:review/fingerprint-history (vec fingerprint-history)}))))

(defn- ^{:stratum 0} attach-needs-decomposition-anomaly
  "Phase 2b: attach the needs-decomposition anomaly to the phase result.
   No more :needs-decomposition? flag bit — verdict carries the signal."
  [ctx fingerprint-history review-cycle-count]
  (let [msg (messages/t :review/needs-decomposition {:iterations review-cycle-count})]
    (assoc-in ctx [:phase :error]
              {:message msg
               :anomaly/category :anomalies.review/needs-decomposition
               :anomaly/message  msg
               :review/cycle-count review-cycle-count
               :review/fingerprint-history (vec fingerprint-history)
               ;; Blocking-count trend across cycles — shows whether this
               ;; was a flat/growing non-convergence or a slow shrink that
               ;; hit the absolute ceiling.
               :review/blocking-counts (get-in ctx [:execution :review-blocking-counts] [])})))

(defn- ^{:stratum 0} attach-reviewer-error-anomaly
  "Attach the anomaly for a review that produced no verdict, as
   `attach-stagnated-anomaly` does for its verdict, so the workflow runner
   and evidence bundle report what happened. The message is the reviewer's
   own error (the `stream-idle` or `stagnation` detail of a timeout, or why
   the reviewer never ran), else the catalog text under `fallback-key`."
  [ctx category fallback-key]
  (let [msg (or (get-in ctx [:phase :result :error :message])
                (messages/t fallback-key))]
    (assoc-in ctx [:phase :error]
              {:message msg
               :anomaly/category category
               :anomaly/message  msg})))

(defn- ^{:stratum 0} attach-repair-handoff
  "Phase 2b: attach repair feedback + a typed handoff so the implementer
   can pick up the work. Does NOT call `phase/request-redirect` anymore
   — the FSM's guarded `:phase/fail` array (registered at compile time
   in `build-phase-state`) decides between on-fail redirect and
   terminal :failed, with `:redirect/inc-count` as the single accounting
   site. `leave-review` just attaches the verdict + feedback to the
   result; the workflow engine handles routing."
  [updated-ctx feedback]
  (let [repair-attempt (inc (get-in updated-ctx [:phase :iterations] 0))
        handoff (phase-handoff/repair-request
                 {:workflow-id (:execution/id updated-ctx)
                  :source-phase :review
                  :target-phase :implement
                  :phase-attempt repair-attempt
                  :feedback feedback})
        phase-result (-> (:phase updated-ctx)
                         (assoc :iterations repair-attempt)
                         (assoc :review-feedback feedback)
                         (assoc :phase/handoff handoff))]
    (-> updated-ctx
        (assoc :phase phase-result)
        (phase-handoff/append-execution-handoff handoff))))

(defn- ^{:stratum 0} record-fingerprint
  "Append the latest review fingerprint to [:execution :review-fingerprints]."
  [ctx fingerprint]
  (update-in ctx [:execution :review-fingerprints] (fnil conj []) fingerprint))

(defn- ^{:stratum 0} record-blocking-count
  "Append this cycle's blocking-issue count to
   [:execution :review-blocking-counts] — the convergence trend signal
   (shrinking across cycles = making progress)."
  [ctx blocking-count]
  (update-in ctx [:execution :review-blocking-counts] (fnil conj []) blocking-count))

(defn- ^{:stratum 0} mark-completed
  "Mark the review phase as completed in the execution-level
   phases-completed list. Only called on the :complete branch."
  [ctx]
  (update-in ctx [:execution :phases-completed] (fnil conj []) :review))

(defn- ^{:stratum 0} attach-verdict
  "Phase 2b: attach the verdict to both the phase-internal `:phase
   :verdict` slot (so phase callers / tests can inspect it) AND the
   phase result's `:output :phase/verdict` slot, where
   `determine-phase-event` reads it before constructing the FSM event."
  [ctx verdict]
  (-> ctx
      (assoc-in [:phase :verdict] verdict)
      (assoc-in [:phase :result :output :phase/verdict] verdict)))

(defn ^{:stratum 0} error-review
  "Handle review phase errors. Retries within budget; on exhaustion
   redirects via `:on-fail` (typically to `:implement`) when set,
   otherwise propagates. Delegates to the shared `phase/handle-error`
   helper."
  [ctx ex]
  (phase/handle-error ctx ex 2))

(defn- ^{:stratum 0} accumulate-base-ctx
  "Apply the always-on context updates: phase metadata, metrics, and
   execution-level rollups."
  [ctx end-time duration-ms phase-status metrics iterations]
  (-> ctx
      (assoc-in [:phase :ended-at] end-time)
      (assoc-in [:phase :duration-ms] duration-ms)
      (assoc-in [:phase :status] phase-status)
      (assoc-in [:phase :metrics] metrics)
      (assoc-in [:metrics :review :duration-ms] duration-ms)
      (assoc-in [:metrics :review :repair-cycles] (dec iterations))
      (update-in [:execution/metrics :tokens] (fnil + 0) (:tokens metrics 0))
      (update-in [:execution/metrics :cost-usd] (fnil + 0.0) (:cost-usd metrics 0.0))
      (update-in [:execution/metrics :duration-ms] (fnil + 0) (:duration-ms metrics 0))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolve-implement-artifact
  "Resolve the implement-phase artifact using ordered strategies, from
   most-direct (full content already in the result) to last-resort
   (rebuild from the worktree).

   1. Lightweight outer artifact (paths-only) — read content from disk
      using `:code/file-paths` so review sees what landed even though
      the phase-boundary persist already cleaned the worktree.
   2. Outer `:artifact` already includes `:code/files`.
   3. Inner result's `:artifact` already includes `:code/files`.
   4. Result map IS the artifact (has `:code/files`).
   5. Inner result's `:output` includes `:code/files`.
   6. Metadata-only outer artifact merged over a worktree
      git-status snapshot (legacy fallback).
   7. Worktree git-status snapshot alone (env-promotion model)."
  [implement-phase-result ctx]
  (let [outer-artifact     (:artifact implement-phase-result)
        inner-artifact     (get-in implement-phase-result [:result :artifact])
        inner-output       (get-in implement-phase-result [:result :output])
        worktree-path      (or (get ctx :execution/worktree-path)
                               (get ctx :worktree-path))
        base-branch        (or (get-in ctx [:execution/environment-metadata :base-branch])
                               (get-in ctx [:execution/opts :branch])
                               (get-in ctx [:execution/input :branch]))
        base-refs          (cond-> []
                             (get-in ctx [:execution/environment-metadata :base-sha])
                             (conj (get-in ctx [:execution/environment-metadata :base-sha]))
                             base-branch
                             (conj (str "origin/" base-branch) base-branch))
        worktree-artifact  (when worktree-path
                             (or (agent/collect-worktree-files worktree-path base-refs)
                                 (agent/collect-written-files (agent/empty-snapshot)
                                                              worktree-path)))]
    (or
     (rehydrate-from-paths outer-artifact worktree-path)
     (when (:code/files outer-artifact)        outer-artifact)
     (when (:code/files inner-artifact)        inner-artifact)
     (when (:code/files implement-phase-result) implement-phase-result)
     (when (:code/files inner-output)          inner-output)
     (when (and outer-artifact worktree-artifact)
       (merge worktree-artifact outer-artifact))
     worktree-artifact)))

(defn- ^{:stratum 1} apply-verdict
  "Carry out the side-effects implied by a verdict — attach anomalies
   for terminal verdicts, attach handoff feedback for repair-requested,
   mark completed for approved and accept-with-warnings unless the phase's
   gates failed (a denial or an unacknowledged decision outranks review
   acceptance; the phase stays :failed and is not counted). The FSM drives
   the actual phase transition; this fn only enriches the ctx with
   payload data that evidence-bundle / downstream phases consume."
  [verdict updated-ctx feedback fingerprint-history review-cycle-count gate-failed?]
  (case verdict
    :stagnated
    (attach-stagnated-anomaly updated-ctx fingerprint-history)

    :needs-decomposition
    (attach-needs-decomposition-anomaly updated-ctx fingerprint-history review-cycle-count)

    :repair-requested
    (attach-repair-handoff updated-ctx feedback)

    :exhausted
    updated-ctx

    :review/backend-timeout
    (attach-reviewer-error-anomaly updated-ctx :anomalies.review/backend-timeout
                                   :review/backend-timeout)

    :review/reviewer-failed
    (attach-reviewer-error-anomaly updated-ctx :anomalies.review/reviewer-failed
                                   :review/reviewer-failed)

    :accept-with-warnings
    (if gate-failed?
      updated-ctx
      (let [review-artifact (get-in updated-ctx [:phase :result :output])
            warnings        (get review-artifact :review/warnings [])]
        ;; Override :phase :status from :failed (set by accumulate-base-ctx because
        ;; reviewer-blocked? was true) back to :completed — the phase succeeds despite
        ;; the warning-only rejection; the PR proceeds with warnings surfaced.
        (-> (mark-completed updated-ctx)
            (assoc-in [:phase :status] :completed)
            (assoc-in [:phase :unresolved-warnings] warnings))))

    :approved
    (cond-> updated-ctx (not gate-failed?) mark-completed)))

(defn- ^{:stratum 1} record-review-cycle
  "Append this review's fingerprint and blocking-issue count to the
   convergence history (stagnation, the no-progress trend, the cycle cap)."
  [ctx current-fp current-blocking-count]
  (-> ctx
      (record-fingerprint current-fp)
      (record-blocking-count current-blocking-count)))

(def ^{:stratum 1} ^:private validated-and-registered-review-defaults?
  "Fails fast on a bad defaults.edn (rule 004) rather than surfacing a
   ClassCastException deep inside the review phase, then registers the
   validated defaults. Tagged as a def (not a bare top-level call) so
   stratum-lint's --fix computes and keeps it at its real same-file
   stratum (references default-config, Layer 0, so it lands at Layer
   1) -- well before the Layer 4 :review defmethod below. A bare call
   here gets swept into the file's appendix (after every real layer,
   defmethod included) regardless of source position, which would
   silently re-open the partial-registration gap this exists to close
   on every future --fix pass."
  (do (conv/validate-convergence-config! default-config)
      (phase/register-phase-defaults! :review default-config)
      true))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} build-review-task
  "Build the task map for the reviewer agent from execution context.

   The reviewer now receives the same `:task/behavior-addendum` that
   implement does — produced by `phase/load-and-filter-behaviors`
   from rules that target `:review` AND carry `:rule/agent-behavior`
   or `:rule/knowledge-content` (rules with neither field, or whose
   context filter excludes the current task, are not appended). Rules are
   filtered by the changed files' paths, so glob-scoped rules apply. This
   closes the gap where reviewer was applying generic 'is this good?'
   judgment instead of checking against the rules the standards pack
   surfaces for review-phase consumers.

   Returns {:task task-map :rules-manifest manifest-or-nil}."
  [ctx]
  (let [input (get-in ctx [:execution/input])
        implement-phase-result (get-in ctx [:execution/phase-results :implement])
        verify-phase-result (get-in ctx [:execution/phase-results :verify])
        {:keys [formatted manifest]} (kb-helpers/inject-with-manifest
                                       (:knowledge-store ctx) :reviewer (get input :tags []))
        artifact (resolve-implement-artifact implement-phase-result ctx)
        ;; Thesium Codex push delivery for the reviewer (SPEC §7.3): rendered
        ;; landings as a prompt section — the quality-signals board, because a
        ;; reviewer IS a quality signal deciding whether to trust itself.
        codex-outcome (codex-pin/landings-outcome :review (get-in ctx [:execution/logger]))
        codex-landings (:text codex-outcome)
        changed-paths (changed-file-paths artifact)
        behavior-addendum (phase/load-and-filter-behaviors
                            :review {:task     {:task/intent (:intent input)}
                                     :artifact {:artifact/paths changed-paths}})
        task (cond-> {:task/id (random-uuid)
                      :task/type :review
                      :task/description (:description input)
                      :task/title (:title input)
                      :task/intent (:intent input)
                      :task/constraints (:constraints input)
                      :task/artifact artifact
                      :task/tests (build-verify-review-input verify-phase-result)}
               ;; DAG sub-workflows carry per-task scope at `:files-in-scope`
               ;; (set by `dag-orchestrator/task-sub-input`); pass it through so
               ;; the reviewer agent's `effective-review-scope`
               ;; (in `ai.miniforge.agent.reviewer`, not the `agent` interface
               ;; alias above) can prefer it over the broader spec-level
               ;; `:scope` nested in intent.
               (seq (:files-in-scope input))
               (assoc :task/files-in-scope (vec (:files-in-scope input)))
               formatted
               (assoc :task/knowledge-context formatted)
               behavior-addendum
               (assoc :task/behavior-addendum behavior-addendum)
               codex-landings
               (assoc :task/codex-landings codex-landings))]
    {:task task
     :rules-manifest manifest
     :codex-outcome codex-outcome}))

(defn ^{:stratum 2} leave-review
  "Post-processing for review phase.

   Records review metrics: issues found, approval status.
   When review decision is :changes-requested and within iteration budget,
   sets status to :failed with a redirect transition request so the execution
   engine jumps back to implement with the review feedback attached.

   Stagnation guard: if the reviewer's actionable-issue fingerprint is
   identical to the immediately prior iteration's, the repair loop has
   produced no movement on the blocking complaints. Terminate with
   :anomalies.review/stagnation instead of redirecting — better to
   surface the loop than burn another budget cycle.

   Warning-churn guard: if the reviewer only raises warnings (no blocking
   issues) for max-warning-only-cycles consecutive cycles, apply the
   configured :review/warning-churn-policy instead of looping indefinitely.
   The cycle count persists at [:execution :review-warning-only-cycles]
   across phase re-entries, like fingerprints."
  [ctx]
  ;; Gap-instrument miss recording (T2 s3): best-effort, opt-in, and it
  ;; must never change the outcome it measures.
  (gap-wiring/record-phase-misses! ctx :review)
  (let [end-time    (System/currentTimeMillis)
        duration-ms (- end-time (get-in ctx [:phase :started-at]))
        result      (get-in ctx [:phase :result])
        metrics     (-> (get result :metrics {:tokens 0 :duration-ms duration-ms})
                        (assoc :duration-ms duration-ms))
        iterations  (get-in ctx [:phase :iterations] 1)
        gate-failed? (phase-gate/gate-failed? (:phase ctx))
        ;; All convergence decision logic is pure in review-convergence; this
        ;; interceptor gathers the ctx inputs, then applies the decision.
        decision (conv/compute-review-decision
                  {:review-artifact          (get result :output)
                   :review-decision          (get-in result [:output :review/decision])
                   :result                   result
                   :prior-fingerprints       (get-in ctx [:execution :review-fingerprints] [])
                   :prior-blocking-counts    (get-in ctx [:execution :review-blocking-counts] [])
                   :prior-warning-only-count (get-in ctx [:execution :review-warning-only-cycles] 0)
                   :gate-failed?             gate-failed?
                   :within-budget?           (< iterations
                                                (get-in ctx [:phase :budget :iterations]
                                                        (get-in default-config [:budget :iterations])))
                   :max-no-progress-attempts (get-in ctx [:phase :budget :max-no-progress-attempts]
                                                     conv/default-max-no-progress-attempts)
                   :absolute-max-attempts    (get-in ctx [:phase :budget :absolute-max-redirect-attempts]
                                                     conv/default-absolute-max-redirect-attempts)
                   :max-warning-only-cycles  (get default-config :review/max-warning-only-cycles
                                                  conv/default-max-warning-only-cycles)
                   :warning-churn-policy     (get default-config :review/warning-churn-policy
                                                  conv/default-warning-churn-policy)})
        {:keys [verdict review-cause phase-status reviewer-blocked? failed-review? current-fp
                current-blocking-count warning-only-count review-cycle-count feedback]} decision
        prior-history (get-in ctx [:execution :review-fingerprints] [])
        ;; A reviewer that failed reviewed nothing: its empty fingerprint and
        ;; zero count would spend a cycle of the cap and break the trend.
        updated-ctx (cond-> (-> ctx
                                (accumulate-base-ctx end-time duration-ms phase-status
                                                     metrics iterations)
                                (attach-verdict verdict))
                      (not failed-review?) (record-review-cycle current-fp current-blocking-count)
                      reviewer-blocked? (record-warning-cycle-count warning-only-count))
        next-ctx (apply-verdict verdict updated-ctx feedback
                                (conj prior-history current-fp) review-cycle-count
                                gate-failed?)]
    (when (= :repair-requested verdict)
      (knowledge/capture-feedback-learning!
       (:knowledge-store ctx) :reviewer
       (get-in ctx [:execution/input :title]) feedback))
    (phase/emit-phase-completed! next-ctx :review
      ;; :outcome from the FINAL (verdict-corrected) status, not phase-status:
      ;; apply-verdict promotes :accept-with-warnings to :completed.
      (merge {:outcome     (phase/outcome result (= :completed (get-in next-ctx [:phase :status])))
              :duration-ms duration-ms
              :tokens      (:tokens metrics 0)}
             (phase-terminal/derive-termination-reason result nil)
             (when review-cause {:review/cause review-cause})))
    next-ctx))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} enter-review
  "Execute review phase.

   Runs code review, quality checks, and policy validation."
  [ctx]
  (let [config (phase/merge-with-defaults (get-in ctx [:phase-config]))
        {:keys [gates budget]} config
        start-time (System/currentTimeMillis)
        ;; Emit phase-started telemetry event
        _ (phase/emit-phase-started! ctx :review)
        reviewer-agent (agent/create-reviewer
                        (select-keys ctx [:llm-backend]))
        {:keys [task rules-manifest codex-outcome]} (build-review-task ctx)
        on-chunk (create-streaming-callback ctx :review)
        agent-ctx (cond-> ctx on-chunk (assoc :on-chunk on-chunk))

        ;; Emit agent-started telemetry event
        _ (phase/emit-agent-started! agent-ctx :review :reviewer)

        result (try
                 (agent/invoke reviewer-agent task agent-ctx)
                 (catch Exception e
                   (response/failure e)))

        ;; Emit agent-completed telemetry event
        _ (phase/emit-agent-completed! agent-ctx :review :reviewer result)

        ;; SPEC §7.4.3 provenance. nil reads: landings arrive in the prompt, so no pin file exists to read.
        ;; Attached before enter-context stores the result so
        ;; gates and the gap ledger can see it — on FAILURES too (:output
        ;; starts nil on response/failure): the consultation happened in
        ;; build-review-task whatever the reviewer did next, and §7.7.2.1
        ;; records per consultation, not per success. §7.7.2: the
        ;; reviewer result carries the session's recorded peg answers
        ;; and the lost-vs-unanswered answer-log marker — hand both
        ;; through.
        result (codex-pin/attach-consultation
                 result
                 (codex-pin/consultation-summary codex-outcome nil
                                                 (:codex-answers result)
                                                 (:codex-answer-log result)))]

    (-> (phase/enter-context ctx :review :reviewer gates budget start-time result)
        (assoc-in [:phase :rules-manifest] rules-manifest))))

;------------------------------------------------------------------------------ Layer 4

;; Registry method
(defmethod ^{:stratum 4} phase/get-phase-interceptor-method :review
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name ::review
     :config merged
     :enter (fn [ctx]
              (enter-review (assoc ctx :phase-config merged)))
     :leave leave-review
     :error error-review}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  validated-and-registered-review-defaults?
  (phase/get-phase-interceptor {:phase :review})
  (phase/get-phase-interceptor {:phase :review :on-fail :implement})
  (phase/phase-defaults :review)
  :leave-this-here)
