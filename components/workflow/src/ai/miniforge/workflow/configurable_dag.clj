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
(ns ai.miniforge.workflow.configurable-dag
  "Hand a configurable workflow's plan to the DAG orchestrator: decide
   whether a plan phase's result runs as a DAG, run its tasks, fold the
   DAG result into the execution context, and build the error entry for
   a DAG run that failed."
  (:require
   [ai.miniforge.workflow.configurable-result :as results]
   [ai.miniforge.workflow.dag-finalize :as dag-finalize]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-task-execution :as dag-task-execution]
   [ai.miniforge.workflow.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dag-execution-failed-message
  []
  (messages/t :configurable/dag-execution-failed))

(defn ^{:stratum 0} extract-plan-from-result
  "The first plan a phase result's artifacts carry, if any: a handler's raw
   plan as is, or the plan an agent phase's :plan artifact holds as its
   :artifact/content."
  [phase-result]
  (some (fn [artifact]
          (cond
            (:plan/id artifact) artifact
            (= :plan (:artifact/type artifact)) (:artifact/content artifact)))
        (:artifacts phase-result)))

(defn- ^{:stratum 0} pre-completed-dag-task-ids
  [ctx execution-context]
  (get-in ctx
          [:execution/opts :pre-completed-dag-tasks]
          (get execution-context :pre-completed-dag-tasks #{})))

(defn- ^{:stratum 0} notify-dag-task-start
  [on-phase-start ctx task-id]
  (when on-phase-start
    (on-phase-start ctx
                    {:phase/id :dag-task
                     :task-id task-id})))

(defn- ^{:stratum 0} notify-dag-task-complete
  [on-phase-complete ctx task-id result]
  (when on-phase-complete
    (on-phase-complete ctx
                       {:phase/id :dag-task
                        :task-id task-id}
                       result)))

(defn- ^{:stratum 0} dag-parallelization-enabled?
  [execution-context]
  (not (:disable-dag-parallelization execution-context)))

(defn- ^{:stratum 0} dag-can-run-tasks?
  [execution-context]
  (or (not (dag-task-execution/runs-sub-workflow? execution-context))
      (some? (:execution/run-pipeline-fn execution-context))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} dag-failure-error
  "The :execution/errors entry for a failed DAG run. An operator cancel is
   recorded as :dashboard-stop with the stop anomaly's message and data, the
   entry `execution-dag` and the runner write for the same cancel. Any other
   failure is :dag-execution-failed, with a message naming each failed task
   the result lists, or the generic DAG-failure message when it lists none."
  [dag-result]
  (if (:cancelled? dag-result)
    (let [stop (:error dag-result)]
      (results/execution-error :dashboard-stop
                               (:anomaly/message stop)
                               {:data (:anomaly/data stop)}))
    (results/execution-error :dag-execution-failed
                             (or (dag-finalize/failure-message dag-result)
                                 (dag-execution-failed-message)))))

(defn- ^{:stratum 1} build-dag-context
  "The DAG orchestrator's context for a configurable run: EXECUTION-CONTEXT,
   the caller's flat options, with the run context CTX's :execution/opts and
   :execution/input, which the DAG's tasks read their run options and
   repository from, as a standard run's DAG context
   (`execution-dag/dag-context`) holds them."
  [ctx execution-context callbacks]
  (let [{:keys [on-phase-start on-phase-complete]} callbacks
        pre-completed-ids (pre-completed-dag-task-ids ctx execution-context)]
    (assoc execution-context
           :execution/opts (:execution/opts ctx)
           :execution/input (:execution/input ctx)
           :workflow-id (:execution/id ctx)
           :execution/workflow (:execution/workflow ctx)
           :pre-completed-ids pre-completed-ids
           :pre-completed-branches (get-in ctx [:execution/opts :pre-completed-dag-branches]
                                           (get execution-context :pre-completed-dag-branches {}))
           :on-task-start
           (fn [task-id]
             (notify-dag-task-start on-phase-start ctx task-id))
           :on-task-complete
           (fn [task-id result]
             (notify-dag-task-complete on-phase-complete ctx task-id result)))))

(defn ^{:stratum 1} should-parallelize-plan?
  "The plan of a successful :plan phase when it is parallelizable, DAG
   parallelization is on, and the DAG can run its tasks; nil otherwise.
   With an :llm-backend, each task runs a sub-workflow through
   :execution/run-pipeline-fn, which only the caller can supply."
  [phase-id phase-result execution-context]
  (let [plan (when (= :plan phase-id)
               (extract-plan-from-result phase-result))]
    (when (and plan
               (results/configurable-success? phase-result)
               (dag-parallelization-enabled? execution-context)
               (dag-can-run-tasks? execution-context)
               (dag-orch/parallelizable-plan? plan))
      plan)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-dag-for-plan
  "Execute plan tasks via the DAG orchestrator and merge results into context."
  [ctx plan execution-context callbacks]
  (let [pre-completed-artifacts (get-in ctx [:execution/opts :pre-completed-artifacts] [])
        dag-context (build-dag-context ctx execution-context callbacks)
        dag-result (dag-orch/execute-plan-as-dag plan dag-context)
        pr-infos (:pr-infos dag-result)
        dag-metrics (get dag-result :metrics results/zero-metrics)
        dag-artifacts (concat pre-completed-artifacts
                              (:artifacts dag-result []))
        ctx-with-dag (-> ctx
                         (update :execution/artifacts into dag-artifacts)
                         (update :execution/metrics results/merge-phase-metrics dag-metrics)
                         (assoc-in [:execution/phase-results :dag-execution] dag-result)
                         (assoc :execution/dag-result dag-result))]
    (cond-> ctx-with-dag
      (seq pr-infos) (assoc :execution/dag-pr-infos pr-infos))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (dag-failure-error {:success? false :tasks-failed 1})
  :leave-this-here)
