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
(ns ai.miniforge.job-run.interface
  "API surface class 1 (internal EDN). The state model of a hosted job's run:
   fsm machines for execution, environment, domain, delivery and each control,
   and invariants across them, read from `config/job-run/model.edn`, and the
   run's projection onto job-contract's `Job` record. Pure."
  (:require
   [ai.miniforge.job-run.model :as model]
   [ai.miniforge.job-run.projection :as projection]
   [ai.miniforge.job-run.refusal :as refusal]
   [ai.miniforge.job-run.schema :as schema]
   [ai.miniforge.job-run.transition :as transition]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Admission
  "The Malli schema of an admission, what `admit` takes: the run's id, its
   workflow, when it was created and the policy revision it runs under."
  schema/Admission)

(def ^{:stratum 0} Event
  "The Malli schema of an event, the shape `transition` checks before it
   applies one: the dimension, the state it enters and when, and the
   fields a control or a candidate carries."
  schema/Event)

(def ^{:stratum 0} ControlProof
  "The private, receipt-backed binding of a provider control."
  schema/ControlProof)

(defn ^{:stratum 0} next-history-hash
  "The `:run/history-hash` a run has after `event`, from `history-hash`, its
   hash before it: the step `transition` chains. A store that keeps events
   apart from the run checks each stored link with it."
  [history-hash event]
  (transition/next-history-hash history-hash event))

(defn ^{:stratum 0} admit
  "A new run from `admission`, `{:run/id :run/workflow :run/created-at
   :run/policy-revision}`: every dimension in its initial state, no
   controls, revision 0. An :invalid-input anomaly for any other shape."
  [admission]
  (or (refusal/invalid schema/Admission admission)
      (transition/admit model/model admission)))

(defn ^{:stratum 0} transition
  "`run` after `event`, which enters `:event/to` in `:event/dimension` at
   `:event/at`. A control event names `:event/control-id`; the one that
   queues it carries `:event/kind` and, for a decision kind,
   `:event/decision`. It may carry a private `:event/control-intent` from
   the service. Entering `:candidate` carries `:event/candidate-hash`.
   A recorded event raises `:run/revision` by one and chains
   `:run/history-hash`.

   Otherwise an anomaly: :invalid-input for a run or an event of another shape,
   :not-found for a control the run lacks, :conflict for a transition the
   machine lacks or for invariants the run would break (`:invariants`)."
  [run event]
  (or (refusal/invalid schema/Run run)
      (refusal/invalid schema/Event event)
      (transition/transition model/model run event)))

(defn ^{:stratum 0} event-record
  "`event` as job-contract's `Event` record. An :invalid-input anomaly for
   an event job-run's `Event` schema refuses; whether the state belongs to
   its dimension, the contract checks when it writes the record."
  [event]
  (or (refusal/invalid schema/Event event)
      (projection/event event)))

(defn ^{:stratum 0} job
  "`run` as job-contract's `Job` record. Pending approvals are not part of
   the run model yet, so that list is empty. An :invalid-input anomaly for
   a run of another shape."
  [run]
  (or (refusal/invalid schema/Run run)
      (projection/job run)))

(comment
  (let [at (java.time.Instant/now)
        admission {:run/id (random-uuid) :run/workflow {:id "implement" :version "1.0.0"}
                   :run/created-at at :run/policy-revision "bundle-42"}]
    [(job (admit admission)) (event-record {:event/dimension :execution :event/to :running :event/at at})]))
