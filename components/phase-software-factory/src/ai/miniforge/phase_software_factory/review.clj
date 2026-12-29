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
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.interface.gate :as phase-gate]
   [ai.miniforge.phase-software-factory.codex-pin :as codex-pin]
   [ai.miniforge.phase-software-factory.gap-wiring :as gap-wiring]
   [ai.miniforge.phase-software-factory.phase-config :as phase-config]
   [ai.miniforge.phase-software-factory.phase-terminal :as phase-terminal]
   [ai.miniforge.phase-software-factory.review-convergence :as conv]
   [ai.miniforge.phase-software-factory.review-convergence-config :as conv-config]
   [ai.miniforge.phase-software-factory.review-task :as review-task]
   [ai.miniforge.phase-software-factory.review-verdict :as review-verdict]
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

(def ^{:stratum 1} ^:private validated-and-registered-review-defaults?
  "Fails fast on a bad defaults.edn (rule 004) rather than surfacing a
   ClassCastException deep inside the review phase, then registers the
   validated defaults. Tagged as a def (not a bare top-level call) so
   stratum-lint's --fix computes and keeps it at its real same-file
   stratum (references default-config, Layer 0, so it lands at Layer
   1) -- well before the Layer 2 :review defmethod below. A bare call
   here gets swept into the file's appendix (after every real layer,
   defmethod included) regardless of source position, which would
   silently re-open the partial-registration gap this exists to close
   on every future --fix pass."
  (do (conv-config/validate-convergence-config! default-config)
      (phase/register-phase-defaults! :review default-config)
      true))

(defn ^{:stratum 1} leave-review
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
        termination (phase-terminal/derive-termination-reason result nil)
        cause (when review-cause {:review/cause review-cause})
        ;; A reviewer that failed reviewed nothing: its empty fingerprint and
        ;; zero count would spend a cycle of the cap and break the trend.
        updated-ctx (cond-> (-> ctx
                                (accumulate-base-ctx end-time duration-ms phase-status
                                                     metrics iterations)
                                (attach-verdict verdict)
                                ;; The runner's :workflow/phase-completed reads the
                                ;; termination reason from the phase map, and the
                                ;; runner records that map, review cause included,
                                ;; as the phase result.
                                (update :phase merge termination cause))
                      (not failed-review?) (review-verdict/record-review-cycle current-fp current-blocking-count)
                      reviewer-blocked? (record-warning-cycle-count warning-only-count))
        next-ctx (review-verdict/apply-verdict verdict updated-ctx feedback
                                               (conj prior-history current-fp) review-cycle-count
                                               gate-failed?)]
    (when (= :repair-requested verdict)
      (knowledge/capture-feedback-learning!
       (:knowledge-store ctx) :reviewer
       (get-in ctx [:execution/input :title]) feedback))
    (phase/emit-phase-milestone! next-ctx :review
      ;; :outcome from the FINAL (verdict-corrected) status, not phase-status:
      ;; apply-verdict promotes :accept-with-warnings to :completed.
                                 (merge {:outcome     (phase/outcome result (= :completed (get-in next-ctx [:phase :status])))
                                         :duration-ms duration-ms
                                         :tokens      (:tokens metrics 0)}
                                        termination
                                        cause))
    next-ctx))

(defn ^{:stratum 1} enter-review
  "Execute review phase.

   Runs code review, quality checks, and policy validation."
  [ctx]
  (let [config (phase/merge-with-defaults (get-in ctx [:phase-config]))
        {:keys [gates budget]} config
        start-time (System/currentTimeMillis)
        ;; Only the milestone: the workflow runner publishes :workflow/phase-started.
        _ (phase/emit-milestone-started! ctx :review)
        reviewer-agent (agent/create-reviewer
                        (select-keys ctx [:llm-backend]))
        {:keys [task rules-manifest codex-outcome refusal]} (review-task/build-review-task ctx)
        on-chunk (create-streaming-callback ctx :review)
        agent-ctx (cond-> ctx on-chunk (assoc :on-chunk on-chunk))

        ;; Emit agent-started telemetry event
        _ (phase/emit-agent-started! agent-ctx :review :reviewer)

        ;; A refusal (the change could not be read whole) is the result;
        ;; the reviewer is not run on part of it.
        result (try
                 (if refusal
                   (response/failure (:anomaly/message refusal) {:data (:anomaly/data refusal)})
                   (agent/invoke reviewer-agent task agent-ctx))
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

;------------------------------------------------------------------------------ Layer 2

;; Registry method
(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :review
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name ::review
     :config merged
     :refuse-input review-task/unscoped-input-refusal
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
