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
(ns ai.miniforge.workflow-resume.interface
  "Public API for workflow resume — reconstructing execution context
   from recorded events and preparing a trimmed workflow for re-run.

   Adapters (CLI, HTTP API, dashboard) compose runtime wiring on top;
   this interface is pure.

   Typical use:

       (require '[ai.miniforge.workflow-resume.interface :as wr])

       (def ctx (wr/reconstruct-context events-dir workflow-id))
       (def identity (wr/resolve-workflow-identity ctx select-default-fn))
       (def workflow (load-workflow (:workflow-type identity)
                                    (:workflow-version identity)))
       (def resumed (wr/trim-pipeline workflow (:completed-phases ctx)))
       ;; adapters call run-pipeline on `resumed` with the ctx's
       ;; :completed-dag-tasks / :completed-dag-artifacts threaded into
       ;; :pre-completed-dag-tasks / :pre-completed-artifacts"
  (:require
   [ai.miniforge.workflow-resume.core :as core]
   [ai.miniforge.workflow-resume.rewind :as rewind]))

;------------------------------------------------------------------------------ Layer 0

;; Pure extractors
(def ^{:stratum 0} completed?
  "True when a reconstructed workflow context completed successfully.
   Arg: the context map from `reconstruct-context`. Returns boolean."
  core/completed?)

(def ^{:stratum 0} failed?
  "True when a reconstructed workflow context has failed.
   Arg: the context map from `reconstruct-context`. Returns boolean."
  core/failed?)

(def ^{:stratum 0} paused?
  "True when a reconstructed workflow context reflects a paused DAG.
   Arg: the context map from `reconstruct-context`. Returns boolean."
  core/paused?)

(def ^{:stratum 0} extract-completed-dag-tasks
  "Task IDs that finished successfully as `:dag/task-completed` events.
   Arg: a sequence of events. Returns a set of task-id values."
  core/extract-completed-dag-tasks)

(def ^{:stratum 0} extract-completed-dag-artifacts
  "Artifacts recorded on successful `:dag/task-completed` events.
   Arg: a sequence of events. Returns a vector of artifact maps
   (empty when none)."
  core/extract-completed-dag-artifacts)

(def ^{:stratum 0} extract-completed-dag-branches
  "The branch-registry entries of tasks with `:dag/task-completed` events.
   Arg: a sequence of events. Returns {task-id {:branch :pr-branch
   :commit-sha}}, with `{}` for a task that persisted no branch."
  core/extract-completed-dag-branches)

(def ^{:stratum 0} extract-workspace-checkpoints
  "Workspace persistence records emitted at phase boundaries, used so a
   failed repair loop can resume from the last persisted branch/bundle
   rather than the spec base. Arg: a sequence of events. Returns a vector
   of checkpoint maps {:branch :bundle-path :commit-sha :persist-tier
   :env-id :phase :timestamp}; only records with a :branch and at least
   one of :bundle-path/:commit-sha are kept (empty when none)."
  core/extract-workspace-checkpoints)

(def ^{:stratum 0} extract-dag-pause-info
  "Completed task IDs + pause reason from the last `:dag/paused` event.
   Arg: a sequence of events. Returns {:completed-task-ids set
   :pause-reason keyword-or-nil}, or nil when no pause event exists."
  core/extract-dag-pause-info)

(def ^{:stratum 0} extract-completed-phases
  "Phase names (keywords) that completed — `:success` or `:skipped` outcome
   (see `core/completed-outcomes`). Arg: a sequence of events. Returns a vector
   of phase keywords in event order."
  core/extract-completed-phases)

(def ^{:stratum 0} extract-phase-results
  "Per-phase outcome/duration/timestamp from `:workflow/phase-completed`
   events. Arg: a sequence of events. Returns a map from phase keyword to
   {:outcome :duration-ms :timestamp} (empty when none)."
  core/extract-phase-results)

(def ^{:stratum 0} find-workflow-spec
  "The workflow spec recorded on the first `:workflow/started` event.
   Arg: a sequence of events. Returns the spec value, or nil if the run
   never emitted one."
  core/find-workflow-spec)

;; High-level APIs
(def ^{:stratum 0} reconstruct-context
  "Build a complete resume-context map from a workflow id's events.

   Args:
   - `events-dir`  — base directory (e.g. `~/.miniforge/events`)
   - `workflow-id` — UUID string of the original run

   Returns a map: {:phase-results map :completed-phases vector-of-keywords
   :workflow-spec :workflow-id :completed? bool :failed? bool
   :event-count int :completed-dag-tasks set :completed-dag-artifacts vector
   :workspace-checkpoint :dag-paused? bool :dag-pause-reason keyword-or-nil
   :machine-snapshot :checkpoint-manifest :checkpoint-read-failures
   :resume/checkpoint-root :resume/requires-controller?}. Use the resolved
   root for manifest reads and pinning. A true flag forbids legacy host execution.
   A false flag cannot establish authorization or prove local mode.
   `:checkpoint-read-failures` holds one anomaly per checkpoint file that
   exists but could not be read; adapters should tell the user, since
   what those files held was not restored.

   Returns a canonical anomaly when no valid events exist for the
   workflow (the unreadable checkpoint's own when there is one) or input
   args are invalid. Events failing shape validation (missing/non-keyword
   `:event/type`) are dropped silently."
  core/reconstruct-context)

(def ^{:stratum 0} trim-pipeline
  "Drop the already-completed leading phases from a workflow's pipeline.

   Args: a workflow map with `:workflow/pipeline` and a collection of
   completed phase keywords. Returns the workflow with only the leading
   completed-phase prefix removed (completed phases after the first
   incomplete phase are preserved), or an anomaly on invalid input."
  core/trim-pipeline)

(def ^{:stratum 0} resolve-workflow-identity
  "Resolve `{:workflow-type keyword :workflow-version string}` for a
   resume run.

   Args:
   - `reconstructed` — context map from `reconstruct-context`
   - `fallback-fn`   — 0-arity returning a type keyword or nil

   Preference for type: keyword-valid id from the recorded spec, then the
   machine-snapshot `:execution/workflow-id` (unless a synthetic DAG-task
   key), then `fallback-fn`. Returns a canonical anomaly if no source
   yields a loadable type or input args are invalid."
  core/resolve-workflow-identity)

;; Rewind to a phase
(def ^{:stratum 0} rewind-kept-phases
  "The completed phases a rewind to a phase keeps: those before it.
   Args: a `reconstruct-context` map and the phase. Returns a vector."
  rewind/kept-phases)

(def ^{:stratum 0} checkpointed-phase-results
  "The phase results a phase can build on: those read from the run's
   checkpoint. Arg: a `reconstruct-context` map. Returns nil when the run
   has no checkpoint; its `:phase-results` are then telemetry rebuilt
   from events."
  rewind/checkpointed-results)

(def ^{:stratum 0} unreadable-checkpoint-phase
  "The phase a resume must rewind to because its checkpointed result did
   not read, nil when there is none. Arg: a `reconstruct-context` map.
   Only an unfinished run with an FSM snapshot has one: the snapshot is
   parked after that phase and cannot be restored as is."
  rewind/unreadable-phase)

(def ^{:stratum 0} rewind-refusal
  "Why a rewind to a phase cannot run, or nil when it can. Args: a
   `reconstruct-context` map and the phase. Returns
   `{:resume/reason :phase-results-not-checkpointed :resume/phases [...]}`
   naming the phases the rewind would keep with no checkpointed result."
  rewind/refusal)
