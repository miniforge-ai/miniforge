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
(ns ai.miniforge.workflow.execution-dag
  "After the plan phase, hand the plan to the DAG executor and fold its
   result back into the execution context, or record why the DAG
   executor was skipped.

   Split out of `execution` (rule 210). Landing the tasks' combined changes
   in the run's checkout lives in `dag-combined-output`, the result
   summaries behind the skip diagnostic in `execution-result-summary`, and
   the event publishers in `execution-events`."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.schema.interface :as schema]
            [ai.miniforge.workflow.context :as context]
            [ai.miniforge.workflow.dag-combined-output :as dag-combined]
            [ai.miniforge.workflow.dag-finalize :as dag-finalize]
            [ai.miniforge.workflow.dag-merge-git :as merge-git]
            [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
            [ai.miniforge.workflow.execution-events :as exec-events]
            [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
            [ai.miniforge.workflow.execution-result-summary :as result-summary]
            [ai.miniforge.workflow.execution-transition :as transition]
            [ai.miniforge.workflow.fsm :as workflow-fsm]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-failure-source :as failure-source]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} extract-plan-from-phase-result
  "Extract a plan map from an interceptor-style phase result, if present."
  [phase-result]
  (let [output (get-in phase-result [:result :output])]
    (when (and (map? output) (:plan/id output))
      output)))

(defn- ^{:stratum 0} roll-dag-metrics-into-execution
  "Accumulate DAG sub-workflow tokens / cost / duration into top-line
   `:execution/metrics`. Without this, sub-workflow spend stays buried in
   `:execution/dag-result` and the run summary lies (`Cost: $0.0000` on a
   real spend). Applied on BOTH success and failure paths — tokens were
   spent either way."
  [ctx dag-result]
  (let [{:keys [tokens cost-usd duration-ms cost-unavailable? tokens-unavailable?]} (:metrics dag-result)]
    (cond-> (-> ctx
                (update-in [:execution/metrics :tokens]      (fnil + 0)   (or tokens 0))
                (update-in [:execution/metrics :cost-usd]    (fnil + 0.0) (or cost-usd 0.0))
                (update-in [:execution/metrics :duration-ms] (fnil + 0)   (or duration-ms 0)))
      cost-unavailable? (assoc-in [:execution/metrics :cost-unavailable?] true)
      tokens-unavailable? (assoc-in [:execution/metrics :tokens-unavailable?] true))))

(defn- ^{:stratum 0} dag-failure-error
  "The :execution/errors entry for a failed DAG run. An operator cancel
   is recorded as :dashboard-stop with the stop anomaly's message and
   data, the same entry the runner writes when it sees :stopped at a
   phase boundary, so a cancel reads the same wherever it lands. Any
   other failure is :dag-execution-failed, with a :message naming each
   failed task when the result lists some."
  [dag-result]
  (let [stop    (:error dag-result)
        message (dag-finalize/failure-message dag-result)]
    (if (:cancelled? dag-result)
      {:type    :dashboard-stop
       :message (:anomaly/message stop)
       :data    (:anomaly/data stop)}
      (cond-> {:type       :dag-execution-failed
               :dag-result dag-result}
        message (assoc :message message)))))

(defn- ^{:stratum 0} phase-after-active
  "The phase the workflow enters when the active one (the plan phase, when
   the DAG executor ran) succeeds, or nil when success completes the
   workflow. Read from the compiled execution machine's :phase/succeed
   target for the current state, the same edge the normal transition
   takes: pipeline order, or the phase's :on-success when it has one."
  [ctx]
  (let [machine (:execution/fsm-machine ctx)
        state-id (some-> (:execution/fsm-state ctx) workflow-fsm/current-state)
        target (get-in machine [:workflow/source-states state-id :on :phase/succeed])]
    (get-in machine [:workflow/state->entry target :phase])))

(defn- ^{:stratum 0} dag-context
  "CTX as the DAG orchestrator reads it. The orchestrator files task events
   and merge refs under :workflow-id; a run context holds its id as
   :execution/id. The run lands the tasks' combined output, so the DAG
   builds it."
  [ctx]
  (assoc ctx
         :workflow-id (:execution/id ctx)
         :pre-completed-ids (get-in ctx [:execution/opts :pre-completed-dag-tasks] #{})
         :pre-completed-branches (get-in ctx [:execution/opts :pre-completed-dag-branches] {})
         :dag/combine-output? true))

(defn ^{:stratum 0} redirected-after-delivery?
  "True when the transition from BEFORE to AFTER took a redirect (the
   machine's redirect count rose) in a run whose DAG tasks opened their own
   pull requests. Nothing later in the run changes what those tasks
   delivered, so work a redirect would send the run back to never ships."
  [before after]
  (and (seq (:execution/dag-pr-infos before))
       (> (get after :execution/redirect-count 0)
          (get before :execution/redirect-count 0))))

(defn ^{:stratum 0} record-delivered-failure
  "CTX with why the run ends when PHASE fails after its DAG tasks opened
   their pull requests (see `redirected-after-delivery?`): an
   :execution/errors entry and the matching response-chain failure, as every
   pipeline failure records. The entry becomes the run's selected failure, so
   it carries the phase's own failure, chosen as the run's failure event
   chooses it (the attempt's execution error first): its reason ends the
   message, and its cause (a gate denial, a thrown :enter) and error data
   (an exception's class) keep the run's cause and failure class."
  [ctx phase]
  (let [phase-map (get-in ctx [:execution/phase-results phase] (:phase ctx))
        {:keys [error cause]} (failure-source/select-failure
                               ctx phase (failure-source/execution-error ctx) phase-map)
        data    (when (map? error) (:data error))
        reason  (or (when (string? error) error) (:message error) (:anomaly/message cause))
        params  {:phase (name phase) :reason reason}
        message (if reason
                  (messages/t :dag/delivered-phase-failed params)
                  (messages/t :dag/delivered-phase-ended params))]
    (-> ctx
        (update :execution/errors (fnil conj [])
                (cond-> {:type :dag-delivered-phase-failed :phase phase :message message}
                  cause (assoc :anomaly cause)
                  (seq data) (assoc :data data)))
        (update :execution/response-chain response/add-failure :pipeline
                :anomalies.workflow/dag-delivered-phase-failed
                {:error message :phase phase}))))

(defn ^{:stratum 0} record-combined-failure
  "CTX with why the run ends when the tasks' combined changes, ANOMALY,
   could not be merged or landed in the run's checkout: an :execution/errors
   entry and the matching response-chain failure."
  [ctx anomaly]
  (let [message (:anomaly/message anomaly)]
    (-> ctx
        (update :execution/errors (fnil conj [])
                {:type :dag-combined-output-failed :message message :anomaly anomaly})
        (update :execution/response-chain response/add-failure :pipeline
                :anomalies.workflow/dag-combined-output-failed
                {:error message}))))

(defn ^{:stratum 0} record-combined-unavailable
  "CTX with a warning that the run's checkout lacks the work of the tasks
   UNAVAILABLE names (they finished in an earlier attempt), so a run that
   goes on to pass completes with warnings rather than clean."
  [ctx unavailable]
  (let [missing (:combined/missing unavailable)]
    (-> ctx
        (update :execution/errors (fnil conj [])
                {:type    :dag-combined-output-unavailable
                 :message (messages/t :dag/combined-unavailable
                                      {:tasks (str/join ", " (map str missing))})
                 :tasks   missing})
        (assoc :execution/completed-with-warnings? true))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} dag-skip-reason
  "Return the reason DAG execution should be skipped, or nil if it should proceed.
   Reasons are keywords — :not-plan-phase, :governed, :disabled, :no-plan-id,
   :no-tasks, :plan-failed. A failed plan phase (including one its gates denied)
   keeps its plan output, but its tasks are never executed. A governed run's
   plan runs in its own task capsule, in the phases after plan: a DAG task is
   a run on a host worktree, and would get the run's LLM client, whose calls
   run in this run's capsule (N11 §6.1)."
  [phase-name phase-result ctx]
  (cond
    (not= :plan phase-name) :not-plan-phase
    (= :governed (:execution/mode ctx)) :governed
    (:disable-dag-execution ctx) :disabled
    :else (let [plan (extract-plan-from-phase-result phase-result)]
            (cond
              (nil? plan) :no-plan-id
              (empty? (:plan/tasks plan)) :no-tasks
              (phase/failed? phase-result) :plan-failed
              :else nil))))

(defn ^{:stratum 1} apply-dag-failure
  "Apply a failed DAG result to the execution context. A DAG the operator
   stopped ends the run :cancelled (N2 §2.2)."
  [ctx dag-result transition-to-failed-fn]
  (let [transition (if (:cancelled? dag-result) context/transition-to-cancelled transition-to-failed-fn)]
    (transition
     (-> ctx
         (assoc :execution/dag-result dag-result)
         (roll-dag-metrics-into-execution dag-result)
         (update :execution/errors conj (dag-failure-error dag-result))))))

(defn ^{:stratum 1} dag-skip-diagnostic
  "Produce a structured snapshot of phase-result for :no-plan-id / :no-tasks
   skips. Keys-only (no values) so the event stays bounded and we don't leak
   full plan content into the log.

   Returned shape:
     {:phase-result/keys [...]
      :result/keys       [...]
      :result/status     <value or nil>
      :output/type       :nil | :map | :sequential | :string | :other
      :output/keys       [...] (only if :map)
      :output/has-plan-id? bool (only if :map)
      :plan/task-count   int (only when reason is :no-tasks)
      :result/error      {:error/message ... :anomaly ... :error/data-keys ...}
                         (only when :result is a failure per summarize-error)}"
  [phase-result reason]
  (let [phase-keys    (some-> phase-result keys sort)
        result        (:result phase-result)
        result-keys   (some-> result keys sort)
        result-status (:status result)
        output        (:output result)
        output-type   (result-summary/classify-output output)
        output-keys   (when (= :map output-type) (sort (keys output)))
        has-plan-id?  (when (= :map output-type) (boolean (:plan/id output)))
        plan          (extract-plan-from-phase-result phase-result)
        error-summary (result-summary/summarize-error result)]
    (cond-> {:phase-result/keys (vec phase-keys)
             :result/keys       (vec result-keys)
             :result/status     result-status
             :output/type       output-type}
      (seq output-keys)       (assoc :output/keys (vec output-keys))
      (some? has-plan-id?)    (assoc :output/has-plan-id? has-plan-id?)
      error-summary           (assoc :result/error error-summary)
      (= :no-tasks reason)    (assoc :plan/task-count
                                     (count (:plan/tasks plan))))))

(defn ^{:stratum 1} apply-dag-success
  "Apply a successful DAG result to the execution context.
   Merges artifact provenance, lands the tasks' combined changes in the
   run's checkout, and advances out of the plan phase. The DAG ran the
   plan's tasks, which is the implement phase's work: when :implement is
   the pipeline's next phase, a synthesized :implement result is recorded
   and that phase is skipped (plan → verify → review → release). Any other
   next phase runs as usual, and no :implement result is recorded for a
   pipeline that has no such phase there.

   When the landing says one task's branch holds all of it
   (`:combined/one-task?`), the context has `:execution/dag-one-task? true`,
   and a pipeline entry with `:skip-after-dag? :one-task` can be skipped."
  [ctx dag-result pipeline transition-to-completed-fn transition-to-failed-fn]
  (let [artifacts    (:artifacts dag-result)
        task-count   (count artifacts)
        ;; The phases after the DAG check the run's checkout, so the
        ;; tasks' combined changes go there first, by the run's deadline
        ;; when it has one.
        parent-wt    (or (get ctx :execution/worktree-path)
                         (System/getProperty "user.dir"))
        landed       (binding [merge-git/*deadline-ms* (get-in ctx [:execution/time-limit :deadline-ms])]
                       (dag-combined/land-combined! parent-wt (:combined-output dag-result)))
        ;; The DAG finished, so its artifacts, its spend and the pull
        ;; requests its tasks opened are kept whether or not the landing
        ;; below succeeds: that work happened and the run summary must show
        ;; it. Observe monitors the tasks' pull requests and the run's
        ;; completion reports them.
        ctx-with-dag (cond-> (-> ctx
                                 (update :execution/artifacts into artifacts)
                                 (assoc :execution/dag-result dag-result)
                                 (roll-dag-metrics-into-execution dag-result))
                       (seq (:pr-infos dag-result))
                       (assoc :execution/dag-pr-infos (:pr-infos dag-result)))]
    (if (anomaly/any-anomaly? landed)
      (transition-to-failed-fn (record-combined-failure ctx-with-dag landed))
      (let [implement-next? (= :implement (phase-after-active ctx))
            ;; Synthesize new-style implement phase result.
            synthesized-implement-result
            {:name   :implement
             :status :completed
             :result {:status         :success
                      :environment-id (get ctx :execution/environment-id)
                      :summary        (messages/t :status/dag-executed-summary
                                                  {:task-count task-count})
                      :metrics        (merge {:task-count task-count}
                                             (:metrics dag-result))}}
            ctx-ready (cond-> ctx-with-dag
                        (= :unavailable (:combined/status landed))
                        (record-combined-unavailable landed)
                        (:combined/one-task? landed)
                        (assoc :execution/dag-one-task? true)
                        implement-next?
                        (assoc-in [:execution/phase-results :implement]
                                  synthesized-implement-result))
            ctx-after-plan
            (transition/apply-phase-transition ctx-ready
                                               :phase/succeed
                                               pipeline
                                               transition-to-completed-fn
                                               transition-to-failed-fn)]
        (if (or (not implement-next?) (phase/failed? ctx-after-plan))
          ctx-after-plan
          (transition/apply-phase-transition (lifecycle/begin-phase-attempt :implement ctx-after-plan)
                                             :phase/succeed
                                             pipeline
                                             transition-to-completed-fn
                                             transition-to-failed-fn))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} try-dag-execution
  "After plan phase, execute all plans via the DAG executor.

   The DAG executor is the universal executor — it handles both parallel
   and sequential plans. Returns updated context with DAG results and
   skipped-to index, or nil if DAG execution is not applicable.

   Always emits :workflow/dag-considered so the event log captures whether
   DAG fired and — when skipped — exactly why."
  [ctx phase-name phase-result pipeline
   transition-to-completed-fn transition-to-failed-fn]
  (let [skip-reason (dag-skip-reason phase-name phase-result ctx)]
    (if skip-reason
      (do
        (when (= :plan phase-name)
          (let [base  {:phase/name phase-name}
                extra (if (contains? #{:no-plan-id :no-tasks} skip-reason)
                        (assoc base :dag/diagnostic
                               (dag-skip-diagnostic phase-result skip-reason))
                        base)]
            (exec-events/emit-dag-considered! ctx :skipped skip-reason extra)
            (exec-events/emit-dag-skipped! ctx skip-reason extra)))
        nil)
      (let [plan (extract-plan-from-phase-result phase-result)
            _ (exec-events/emit-dag-considered! ctx :activated :plan-has-tasks
                                                {:plan/id (:plan/id plan)
                                                 :plan/task-count (count (:plan/tasks plan))})
            _ (exec-events/emit-dag-activated! ctx plan)
            dag-result (dag-orch/execute-plan-as-dag plan (dag-context ctx))]
        (if (schema/succeeded? dag-result)
          (apply-dag-success ctx dag-result pipeline
                             transition-to-completed-fn
                             transition-to-failed-fn)
          (apply-dag-failure ctx dag-result transition-to-failed-fn))))))
