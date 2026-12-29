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
(ns ai.miniforge.workflow.interface.pipeline
  "API surface class 1 (internal domain boundary): Clojure values and EDN,
   called in-process. Interceptor-pipeline workflow APIs."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.workflow.chain-binding-evidence :as binding-evidence]
   [ai.miniforge.workflow.boundary.chain-admission :as chain-admission]
   [ai.miniforge.workflow.boundary.chain-retention :as chain-retention]
   [ai.miniforge.workflow.chain-loader :as chain-loader]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orchestrator]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-outcome :as outcome]
   [ai.miniforge.workflow.runner-time-limit :as time-limit]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} redact-chain-binding
  "Redact a binding report with target/source context. Never use reporting values as execution inputs."
  [record]
  (if (map? record) (binding-evidence/redact (into {} record)) (redaction/marker)))

;; Pipeline API
(def ^{:stratum 0} run-pipeline
  "Execute a workflow's interceptor pipeline end-to-end. Args:
   [workflow input] or [workflow input opts]. Acquires the execution
   environment, runs phases, validates, publishes, and always cleans up.
   Returns the final execution context map; throws a slingshot anomaly on
   governed-mode misconfiguration."
  runner/run-pipeline)

(defn ^{:stratum 0} with-run-time-limit
  "OPTS, the run-pipeline opts of a run of WORKFLOW starting now, with the
   run's :run-time-limit when it has one: a governed run does (N11 §2.2).
   A caller that acquires the run's capsule itself calls this first, then
   gives the capsule `capsule-deadline-ms` of that limit."
  [workflow opts]
  (time-limit/with-run-time-limit workflow opts (clock/now-ms)))

(defn ^{:stratum 0} longest-limit-seconds
  "The longest time limit, in seconds, a run starting now can have: its
   deadline in epoch milliseconds must fit in a long."
  []
  (time-limit/longest-limit-seconds (clock/now-ms)))

(def ^{:stratum 0} capsule-deadline-ms
  "The :deadline-ms for a capsule acquired now for a run with this
   :run-time-limit; nil without one. Throws the run's
   :anomalies.executor/timeout when the deadline has passed."
  outcome/capsule-deadline-ms)

(def ^{:stratum 0} call-before-deadline
  "[(f) nil] for F, a capsule acquisition run before the run has a
   context, or [result timeout] when the run's deadline passed before or
   during it: result is what F returned after the deadline, for the
   caller to release, or nil when F threw the run's timeout or another
   anomaly after the deadline. Args: [run-limit f]."
  outcome/call-before-deadline)

(def ^{:stratum 0} acquisition-timeout
  "The run's timeout for a capsule acquisition that returned an error
   result after the deadline of this :run-time-limit, nil before it. Args:
   [run-limit failure]."
  outcome/acquisition-timeout)

(def ^{:stratum 0} cancelled?
  "True for a run result that ended :cancelled (N2 2.2)."
  context/cancelled?)

(def ^{:stratum 0} run-outcome
  "How a finished run result ended: :completed, :cancelled or :failed."
  context/run-outcome)

(def ^{:stratum 0} cancellation
  "Who cancelled a :cancelled run result and from where, as its
   :workflow/cancelled event reports it: {:cancel/requested-by
   :cancel/source :cancel/reason? :action/id?}."
  context/cancellation)

(def ^{:stratum 0} build-pipeline
  "Build the interceptor pipeline from a workflow config. Args: [workflow].
   Returns a vector of phase interceptors."
  runner/build-pipeline)

(def ^{:stratum 0} validate-pipeline
  "Validate a workflow's pipeline (phase + execution-machine checks). Args:
   [workflow]. Returns {:valid? boolean :errors [...] :warnings [...]}."
  runner/validate-pipeline)

(defn ^{:stratum 0} run-chain
  "Execute a resolved definition, or return an admission or publication anomaly.
   A present :chain/retention-directory requires durable admission before execution; failures return anomalies.
   :chain/event-stream selects caller-owned current publication with a separate retention directory; :event-stream stays legacy for children.
   Results retain fresh invocation identity and the admitted composition; recovery requires durable storage."
  [chain-def chain-input opts]
  (chain-admission/run-chain chain-def chain-input opts))

(defn ^{:stratum 0} load-chain
  [chain-id version]
  (chain-loader/load-chain chain-id version))

(defn ^{:stratum 0} persist-chain-run!
  "Durably retain an admission record in an existing, controlled canonical directory.
   Same ID/content retries are safe; conflicting versions or run IDs return anomalies.
   Reject secrets rather than alter the executable composition. Does not start execution."
  [directory record]
  (chain-retention/persist! directory record))

(defn ^{:stratum 0} load-chain-run
  "Load the original admission record by run UUID; refuse missing or conflicting manifests.
   This restores identity and composition only, not execution state or permission to resume."
  [directory run-id]
  (chain-retention/load-run directory run-id))

(defn ^{:stratum 0} list-chains
  []
  (chain-loader/list-chains))

(defn ^{:stratum 0} execute-plan-as-dag
  "Execute a normalized plan through the DAG orchestrator.

   Args: [plan context]. Returns an aggregate DAG execution summary with
   :success?, :tasks-completed, :tasks-failed, :tasks-unreached,
   :artifacts, and :metrics."
  [plan context]
  (dag-orchestrator/execute-plan-as-dag plan context))
