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
(ns ai.miniforge.workflow.execution-lifecycle
  "One phase through enter -> gates -> leave, and its result recorded into
   the execution context: response chain, phase results, metrics and
   artifacts.

   Split out of `execution` (rule 210). The gates themselves run in
   `execution-transition`."
  (:require [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase.interface.repair-memory :as memory]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.context :as context]
            [ai.miniforge.workflow.execution-error-handler :as error-handler]
            [ai.miniforge.workflow.execution-transition :as transition]
            [ai.miniforge.workflow.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

;; Atomic operations
(defn ^{:stratum 0} begin-phase-attempt [phase-name ctx]
  (-> ctx
      (dissoc :phase)
      (assoc :execution/attempt-phase phase-name
             :execution/phase-error-offset (count (:execution/errors ctx)))))

(defn- ^{:stratum 0} enter-error-record
  "Build the canonical entry recorded against `:execution/errors` for a
   phase-enter exception. Used uniformly whether or not the interceptor
   defines its own `:error` handler, so the `workflow/failed` event
   always carries the underlying exception message + ex-data."
  [phase-name ex anom]
  {:type :phase-error
   :phase phase-name
   :message (ex-message ex)
   :data (ex-data ex)
   :anomaly anom})

(defn ^{:stratum 0} execute-leave
  "Execute the :leave function of an interceptor.

   Returns updated context."
  [interceptor ctx]
  (let [phase-name (get-in interceptor [:config :phase] (:name interceptor))]
    (if-let [leave-fn (:leave interceptor)]
      (try
        (leave-fn ctx)
        (catch Exception ex
          (let [anom (response/from-exception ex)]
            (-> ctx
                (update :execution/errors conj
                        {:type :leave-error
                         :phase phase-name
                         :message (ex-message ex)
                         :anomaly anom})
                (update :execution/response-chain
                        response/add-failure phase-name
                        (assoc anom :anomaly/category :anomalies.phase/leave-failed
                               :anomaly/phase phase-name)
                        {:error (ex-message ex)})))))
      ctx)))

(defn- ^{:stratum 0} entered-phase-context?
  "True when the phase enter step established the standard phase context.

   Enter-path exceptions are normalized by the interceptor error handler into
   `{:phase {:status :failed :error ...}}`, but that path does not populate the
   normal enter-context keys like `:started-at` or `:result`. In that state the
   corresponding `:leave` function has no valid phase context to finalize."
  [phase-result]
  (and (map? phase-result)
       (contains? phase-result :started-at)
       (contains? phase-result :result)))

(defn ^{:stratum 0} extract-phase-result
  "Extract phase result from context."
  [ctx]
  (get-in ctx [:phase]))

(defn- ^{:stratum 0} skipped-after-dag?
  "True when INTERCEPTOR's pipeline entry says the DAG's tasks already did
   its phase's work and CTX's run executed a DAG whose tasks opened their own
   pull requests: the run does not do that work again for the tasks combined.
   `:skip-after-dag? true` says each task did it. `:skip-after-dag? :one-task`
   says it only for a run whose landed work is all in one task's branch
   (`:execution/dag-one-task?`), and not for a governed run: its tasks are not
   given its execution mode (`dag-sub-workflow/task-sub-opts`), so what they
   checked was not checked in a capsule. When the tasks opened no pull
   requests, the run does the work itself, as it does for any change its own
   implement phase makes."
  [interceptor ctx]
  (let [skip (get-in interceptor [:config :skip-after-dag?])]
    (and (or (true? skip)
             (and (= :one-task skip)
                  (not= :governed (:execution/mode ctx))
                  (true? (:execution/dag-one-task? ctx))))
         (boolean (seq (:execution/dag-pr-infos ctx))))))

(defn- ^{:stratum 0} skip-after-dag
  "CTX holding PHASE-NAME's result as a skip: its enter, gates and leave do
   not run, and the phase succeeds with zero duration and no artifacts."
  [phase-name ctx]
  (assoc ctx :phase {:name phase-name
                     :status :completed
                     :duration-ms 0
                     :artifacts []
                     :result (phase/skipped :dag-tasks-did-phase)}))

(defn ^{:stratum 0} record-phase-metrics
  "Record phase metrics in execution context."
  [ctx phase-result merge-metrics-fn]
  (update ctx :execution/metrics merge-metrics-fn
          (get phase-result :metrics {})))

(defn ^{:stratum 0} record-phase-evidence [ctx phase-result]
  (merge ctx (select-keys (:result phase-result) [:workflow/evidence-bundle-id])))

(defn ^{:stratum 0} record-gate-failures
  "Append a gate-denied phase's structured failures to the run's denial
   history. [:execution/phase-results phase] keeps only the latest attempt,
   so a repair attempt would otherwise see only the newest denial and could
   reintroduce what an earlier round denied."
  [ctx phase-name phase-result]
  (if-let [failures (seq (:phase/gate-failures phase-result))]
    (update ctx :execution/gate-failure-history (fnil conj [])
            {:phase phase-name :gate-failures (vec failures)})
    ctx))

(defn ^{:stratum 0} track-phase-files
  "Track files written by phase for workflow supervision.

   In the new environment model, code changes live in the execution
   environment's git working tree (:execution/worktree-path) rather than
   being serialized into phase results. File tracking via :code/files in
   phase output is therefore a no-op; actual file discovery happens at
   release time via git diff."
  [ctx _phase-result]
  ;; Phase results no longer carry :code/files.
  ;; File changes are in the environment's worktree, captured at release time.
  ctx)

(defn ^{:stratum 0} record-phase-artifacts
  "Record phase artifacts in execution context.

   In the new environment model, phase results carry provenance metadata
   (:environment-id, :summary, :metrics) rather than serialized :code/files.
   The recorded artifact captures lightweight provenance metadata for the
   evidence bundle."
  [ctx phase-result]
  (let [result   (get phase-result :result)
        artifact (when (map? result)
                   (not-empty (select-keys result [:status :environment-id
                                                   :summary :metrics])))]
    (update ctx :execution/artifacts into (if artifact [artifact] []))))

(defn ^{:stratum 0} update-response-chain
  "Update response chain with phase result."
  [ctx phase-name phase-result]
  (if (transition/phase-succeeded? phase-result)
    (update ctx :execution/response-chain
            response/add-success phase-name phase-result)
    (let [gate-errors (:phase/gate-errors phase-result)
          envelope (:phase/decision-envelope phase-result)
          anomaly (if gate-errors
                    (response/gate-anomaly
                     :anomalies.gate/validation-failed
                     (messages/t :phase/gate-failed-phase {:phase (name phase-name)})
                     gate-errors
                     (cond-> {:anomaly/phase phase-name}
                       envelope (assoc :anomaly/envelope-id (:envelope/id envelope))))
                    (response/make-anomaly
                     :anomalies.phase/agent-failed
                     (messages/t :phase/agent-failed-phase {:phase (name phase-name)})
                     {:anomaly/phase phase-name}))]
      (update ctx :execution/response-chain
              response/add-failure phase-name
              anomaly
              phase-result))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-enter
  "Execute the :enter function of an interceptor.

   Returns updated context. When the enter function throws, the
   exception's message + ex-data are appended to `:execution/errors`
   so the eventual `workflow/failed` event surfaces the failure. This
   accumulator is populated even when the interceptor defines its own
   `:error` handler (the handler still runs to set `[:phase :error]`,
   but the workflow-level error list is the authoritative source for
   downstream consumers such as the CLI and bridge surfaces)."
  [interceptor ctx]
  (let [phase-name (get-in interceptor [:config :phase] (:name interceptor))]
    (if-let [enter-fn (:enter interceptor)]
      (try
        (enter-fn ctx)
        (catch Exception ex
          (let [anom (response/from-exception ex)
                error-record (enter-error-record phase-name ex anom)
                ctx-with-error (-> ctx
                                   (update :execution/errors conj error-record)
                                   (update :execution/response-chain
                                           response/add-failure phase-name
                                           (assoc anom
                                                  :anomaly/category :anomalies.phase/enter-failed
                                                  :anomaly/phase phase-name)
                                           {:error (ex-message ex)
                                            :data (ex-data ex)}))]
            (if-let [error-fn (:error interceptor)]
              (error-handler/invoke error-fn ctx-with-error ex error-record)
              (context/transition-to-failed ctx-with-error)))))
      ctx)))

(defn ^{:stratum 1} process-phase-result
  "Process phase result: update response chain, record metrics/files/artifacts.

   Returns updated context."
  [ctx phase-name phase-result merge-metrics-fn]
  (-> ctx
      (update-response-chain phase-name phase-result)
      (assoc-in [:execution/phase-results phase-name] phase-result)
      (record-gate-failures phase-name phase-result)
      (memory/record-result phase-name phase-result)
      (record-phase-evidence phase-result)
      (record-phase-metrics phase-result merge-metrics-fn)
      (record-phase-artifacts phase-result)
      (track-phase-files phase-result)))

;------------------------------------------------------------------------------ Layer 2

;; Composition
(defn ^{:stratum 2} execute-phase-lifecycle
  "Execute phase enter -> gates -> leave lifecycle, or record the phase as
   skipped when its pipeline entry marks work each DAG task already did and
   the run's DAG tasks opened their own pull requests (see
   `skipped-after-dag?`).

   A phase that runs can change the checkout, so it takes away the DAG
   landing's `:execution/dag-one-task?`: a phase after it does its own work.

   Returns [ctx phase-result]."
  [interceptor ctx]
  ;; Clear :phase map before each phase to prevent stale transition requests
  ;; from leaking across phase boundaries.
  (let [phase-name (get-in interceptor [:config :phase] (:name interceptor))
        ctx-clean (begin-phase-attempt phase-name ctx)]
    (if (skipped-after-dag? interceptor ctx-clean)
      (let [ctx-skipped (skip-after-dag phase-name ctx-clean)]
        [ctx-skipped (extract-phase-result ctx-skipped)])
      (let [ctx-entered (execute-enter interceptor (dissoc ctx-clean :execution/dag-one-task?))
            phase-result (extract-phase-result ctx-entered)
            phase-result-gated (transition/apply-gate-validation interceptor phase-result ctx-entered)
            ctx-left (if (entered-phase-context? phase-result-gated)
                       (execute-leave interceptor (assoc ctx-entered :phase phase-result-gated))
                       (assoc ctx-entered :phase phase-result-gated))]
        [ctx-left (extract-phase-result ctx-left)]))))
