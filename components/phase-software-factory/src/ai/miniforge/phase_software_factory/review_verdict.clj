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
(ns ai.miniforge.phase-software-factory.review-verdict
  "What a review verdict does to the context: the anomaly a terminal
   verdict attaches, the repair handoff for :repair-requested, the
   completion mark for an accepted review, and the convergence history
   each review cycle appends. Split out of `review` (rule 210 layer budget)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.phase-handoff :as phase-handoff]))

;------------------------------------------------------------------------------ Layer 0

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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} apply-verdict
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

(defn ^{:stratum 1} record-review-cycle
  "Append this review's fingerprint and blocking-issue count to the
   convergence history (stagnation, the no-progress trend, the cycle cap)."
  [ctx current-fp current-blocking-count]
  (-> ctx
      (record-fingerprint current-fp)
      (record-blocking-count current-blocking-count)))
