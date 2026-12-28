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
(ns ai.miniforge.pipeline-runner.interface
  (:require [ai.miniforge.pipeline-runner.backend :as execution]
            [ai.miniforge.pipeline-runner.core :as core]
            [ai.miniforge.pipeline-runner.interface.backend :as backend]
            [ai.miniforge.pipeline-runner.preflight :as preflight]
            [ai.miniforge.pipeline-runner.record-outcomes :as record-outcomes]
            [ai.miniforge.pipeline-runner.recording :as recording]
            [ai.miniforge.pipeline-runner.run :as run]
            [ai.miniforge.pipeline-runner.stage-exec :as stage-exec]
            [ai.miniforge.pipeline-runner.transforms :as transforms]))

;------------------------------------------------------------------------------ Layer 0

;; -- Pipeline Run Status --
(def ^{:stratum 0} run-statuses
  "N3 §2.4 pipeline run statuses"
  core/run-statuses)

;; -- Pipeline Execution --
(defn ^{:stratum 0} create-pipeline-run
  "Create a new PipelineRun record.
   Required: :pipeline-run/pipeline-id, :pipeline-run/version, :pipeline-run/mode
   Returns schema/success with :pipeline-run key."
  [opts]
  (core/create-pipeline-run opts))

(defn ^{:stratum 0} execute-pipeline
  "Execute a pipeline in full-refresh mode.
   Takes a pipeline definition, a map of connector implementations (keyed by connector-ref UUID),
   and an optional context map.
   Returns schema/success or schema/failure with :pipeline-run key."
  [pipeline connectors context]
  (run/execute-pipeline pipeline connectors context))

(defn ^{:stratum 0} preflight
  "Check, without opening any connector, that every connector, transform,
   quality rule and spawn function a pipeline names resolves. A stage that is
   neither :ingest nor :publish and skips processing on purpose declares
   :stage/pass-through? true in its config.
   Returns schema/success with :preflight, or schema/failure whose
   :preflight/problems names each stage id, :preflight/problem kind and the
   missing :preflight/ref."
  [pipeline connectors context]
  (preflight/check pipeline connectors context))

(defn ^{:stratum 0} execute-stage
  "Run one bound stage on its inputs, {:datasets {stage-name records}
   :records [...]} from its dependencies, without a scheduler. Returns the
   stage result with :stage/outcome: :stage.outcome/kind (:succeeded,
   :transient-failure, :permanent-failure or :cancelled),
   :stage.outcome/rejected (records a domain rule rejected) and
   :stage.outcome/artifacts (references to output records).
   A context :cancelled? fn that returns true stops the stage before it
   starts."
  [stage-def connectors context inputs]
  (stage-exec/execute-stage stage-def connectors context inputs))

;; -- Execution Backends --
;; A backend implements ai.miniforge.pipeline-runner.interface.backend/
;; ExecutionBackend; callers use the operations below.
(defn ^{:stratum 0} submit
  "Start running admitted `plan` on `backend`. Returns {:execution/id <the
   plan's :plan/run-id>}; a plan whose run id the backend already has starts
   nothing. A value that is not an admitted plan, a plan altered after
   admission included, is an :invalid-input anomaly, and nothing runs."
  [backend plan]
  (backend/submit backend plan))

(defn ^{:stratum 0} execution-status
  "{:execution/id id :execution/status s}, where s is :pending, :executing,
   :completed, :partial, :failed or :cancelled; a :not-found anomaly for an id the
   backend was not given."
  [backend execution-id]
  (backend/status backend execution-id))

(defn ^{:stratum 0} await-result
  "The run's result, as `execute-pipeline` returns it with :execution/id
   set to the run's id, once the run ends; a :timeout anomaly when it has
   not ended within `timeout-ms`, and the run goes on; an :unavailable
   anomaly when the waiting thread is interrupted, with its interrupt flag
   set again, and the run goes on; an :invalid-input
   anomaly for a timeout that is not a whole number of milliseconds, 0 or
   more, that fits a long; a :not-found anomaly for an unknown id."
  [backend execution-id timeout-ms]
  (backend/await-result backend execution-id timeout-ms))

(defn ^{:stratum 0} cancel-execution
  "Ask the run to stop: no stage starts after this, and a stage already
   running finishes. The run ends :cancelled when a stage was left
   unstarted; when the cancel came during its last stages it ends
   :completed, as their effects did. Returns the status as
   `execution-status` does, or a :not-found anomaly."
  [backend execution-id]
  (backend/cancel backend execution-id))

(defn ^{:stratum 0} local-backend
  "A backend that runs each submitted plan in this process, with
   `execute-pipeline` on a thread of its own, and keeps each run in memory.
   `worker` is {:bind (fn [plan]) :connectors {...} :context {...}}: the
   backend binds the plan on its own side, as a worker in another process
   would bind a plan it decoded. bind returns schema/success with
   :pipeline, or a schema/failure that becomes the run's result."
  [worker]
  (execution/local-backend worker))

(defn ^{:stratum 0} recording-backend
  "A backend over `inner` that appends every operation, and what it
   returned, to the vector in atom `log`, and sends each submitted plan
   through its JSON wire form first: `inner` gets the plan as decoded from
   JSON, and a plan that does not cross is refused before it reaches
   `inner`."
  [inner log]
  (recording/recording-backend inner log))

(defn ^{:stratum 0} select-backend
  "The backend registered under `kind` in `backends`, a map of kind to
   backend, or an `:unsupported` anomaly naming the kinds there are. There
   is no default, and no fallback to the local backend; a nil kind is
   refused even when `backends` has a nil key."
  [backends kind]
  (execution/select-backend backends kind))

(defn ^{:stratum 0} validate-pipeline-run
  "Validate a PipelineRun record."
  [pipeline-run]
  (core/validate-pipeline-run pipeline-run))

;; -- Built-in Transforms --
(defn ^{:stratum 0} record-counts
  "How many records a run's :pipeline-run/record-outcomes account for, under
   :records/total, and how many ended each way: {:records/by-processing
   {state n}, :records/by-verdict {verdict n}, :records/by-delivery
   {publish-stage {delivery n}}}. A way in which none ended has no entry."
  [outcomes]
  (record-outcomes/record-counts outcomes))

(def ^{:stratum 0} built-in-transforms
  "Map of built-in transform type keywords to transform functions.
   Register these in the pipeline execution context under :transforms."
  {:derived-ratio transforms/derived-ratio})

(comment
  (select-backend {} :local))
