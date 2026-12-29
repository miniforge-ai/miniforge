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
(ns ai.miniforge.phase-software-factory.plan
  "Planning phase interceptor.

   Creates implementation plans from specifications.
   Agent: :planner
   Default gates: [:plan-complete]"
  (:require [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase.interface.gate :as phase-gate]
            [ai.miniforge.phase-software-factory.phase-config :as phase-config]
            [ai.miniforge.phase-software-factory.gap-wiring :as gap-wiring]
            [ai.miniforge.phase-software-factory.phase-terminal :as phase-terminal]
            [ai.miniforge.phase-software-factory.plan-agent :as plan-agent]
            [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

;; Defaults
(def ^{:stratum 0} default-config
  "Phase defaults loaded from config/phase/defaults.edn."
  (phase-config/defaults-for :plan))

;; Plan from spec tasks (fast path — no LLM)
(defn ^{:stratum 0} plan-from-spec-tasks
  "Build a plan directly from spec-provided tasks. No LLM call, 0 tokens."
  [input spec-tasks]
  (let [plan {:plan/id (random-uuid)
              :plan/name (or (:title input) (:spec/title input) "spec-provided-plan")
              :plan/tasks (mapv #(update % :task/id (fn [id] (or id (random-uuid)))) spec-tasks)
              :plan/created-at (java.util.Date.)}]
    (response/success plan {:tokens 0
                            :metrics {:tasks-created (count spec-tasks)
                                      :tokens 0
                                      :source :spec-provided}})))

(defn ^{:stratum 0} leave-plan
  "Post-processing for planning phase.

   Records metrics and updates execution state."
  [ctx]
  ;; Gap-instrument miss recording (T2 s3): best-effort, opt-in, and it
  ;; must never change the outcome it measures.
  (gap-wiring/record-phase-misses! ctx :plan)
  (let [start-time (get-in ctx [:phase :started-at])
        end-time (System/currentTimeMillis)
        duration-ms (- end-time start-time)
        result (get-in ctx [:phase :result])
        success? (response/success? result)
        already-satisfied? (= :already-satisfied (:status result))
        ;; Read tokens from :metrics, falling back to a top-level :tokens —
        ;; failure results carry the spent count one or the other way, and we
        ;; merge cost into :execution/metrics REGARDLESS of success so a failed
        ;; plan turn no longer reports $0.
        metrics (-> (get result :metrics {:tokens (get result :tokens 0)
                                          :duration-ms duration-ms})
                    (assoc :duration-ms duration-ms))
        ;; The workflow's gate validation projects a denial onto
        ;; :phase/status. A denied plan fails whatever the planner returned;
        ;; recomputing the status from the agent result alone let a denied
        ;; plan leave as :completed and advance.
        gate-failed? (phase-gate/gate-failed? (:phase ctx))
        ;; already-satisfied is a NEUTRAL success outcome, not a failure.
        succeeded-or-done? (and (not gate-failed?) (or success? already-satisfied?))
        phase-status (cond gate-failed?       :failed
                           already-satisfied? :already-satisfied
                           success?           :completed
                           :else              :failed)
        termination (phase-terminal/derive-termination-reason result nil)
        updated-ctx (-> ctx
                        (assoc-in [:phase :ended-at] end-time)
                        (assoc-in [:phase :duration-ms] duration-ms)
                        (assoc-in [:phase :status] phase-status)
                        (assoc-in [:phase :metrics] metrics)
                        ;; The runner's :workflow/phase-completed reads the
                        ;; termination reason from the phase map.
                        (update :phase merge termination)
                        ;; Count a completed OR already-satisfied plan; not a failure.
                        (cond-> succeeded-or-done?
                          (update-in [:execution :phases-completed] (fnil conj []) :plan))
                        ;; Merge agent metrics into execution metrics on EVERY
                        ;; outcome — tokens were spent whether or not the plan
                        ;; succeeded.
                        (update-in [:execution/metrics :tokens] (fnil + 0) (:tokens metrics 0))
                        (update-in [:execution/metrics :cost-usd] (fnil + 0.0) (:cost-usd metrics 0.0))
                        (update-in [:execution/metrics :duration-ms] (fnil + 0) (:duration-ms metrics 0)))]
    ;; The milestone carries the REAL outcome — never a false :success on a
    ;; failure result (that produced the ✓-then-✗ double-emit).
    (phase/emit-phase-milestone! updated-ctx :plan
                                 (merge {:outcome     (phase/outcome result succeeded-or-done?)
                                         :duration-ms duration-ms
                                         :tokens      (get metrics :tokens 0)}
                                        termination))
    updated-ctx))

(defn ^{:stratum 0} error-plan
  "Handle planning phase errors. Retry within budget, then fail in
   place (Plan historically never honored `:on-fail`; pass
   `redirect? = false` to preserve that semantics)."
  [ctx ex]
  (phase/handle-error ctx ex 3 false))

;------------------------------------------------------------------------------ Layer 1

;; Interceptor implementation
(defn ^{:stratum 1} enter-plan
  "Execute planning phase.

   Reads specification from context, invokes planner agent,
   runs through inner loop with gates.

   When the spec provides :plan/tasks directly, builds the plan from those
   tasks and skips the LLM call entirely."
  [ctx]
  (let [config (phase/merge-with-defaults (get-in ctx [:phase-config]))
        {:keys [gates budget]} config
        start-time (System/currentTimeMillis)
        input (get-in ctx [:execution/input])
        spec-tasks (:plan/tasks input)
        {:keys [result rules-manifest]}
        (if spec-tasks
          {:result (plan-from-spec-tasks input spec-tasks)
           :rules-manifest nil}
          (plan-agent/plan-from-agent ctx input))]
    (-> (phase/enter-context ctx :plan :planner gates budget start-time result)
        (assoc-in [:phase :rules-manifest] rules-manifest))))

;------------------------------------------------------------------------------ Layer 2

;; Registry method
(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :plan
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name ::plan
     :config merged
     :enter (fn [ctx]
              (enter-plan (assoc ctx :phase-config merged)))
     :leave leave-plan
     :error error-plan}))

;; Register defaults on load
(phase/register-phase-defaults! :plan default-config)

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Get plan interceptor with defaults
  (phase/get-phase-interceptor {:phase :plan})

  ;; Get with overrides
  (phase/get-phase-interceptor {:phase :plan
                                :budget {:tokens 20000}})

  ;; Check defaults
  (phase/phase-defaults :plan)

  :leave-this-here)
