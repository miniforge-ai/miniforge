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
(ns ai.miniforge.workflow-resume.core
  "Pure reconstruction of execution context from recorded event streams.

   This is the domain core of workflow resume: given a workflow id, it
   reads the event history (via event-stream/reader), extracts the set
   of phases + DAG tasks that have already completed, and builds the
   trimmed workflow and pre-completed task set the workflow runner
   needs in order to pick up where the original run left off.

   Zero I/O beyond the event-stream reader. Zero display. Zero runtime
   wiring. Adapters (CLI, HTTP API, dashboard) compose those on top.

   Validation boundary: public API fns (`reconstruct-context`,
   `trim-pipeline`, `resolve-workflow-identity`) validate their inputs
   via `schema/validate` before the pure core runs. Events read from
   disk are filtered with `schema/valid-event?` — events without a
   keyword `:event/type` are dropped at the boundary, so everything
  the extractors see is well-shaped."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.workflow-resume.completion :as completion]
   [ai.miniforge.workflow-resume.definition :as definition]
   [ai.miniforge.workflow.interface.checkpoints :as workflow-checkpoints]
   [ai.miniforge.workflow-resume.schema :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Pure extractors over an event sequence
(defn ^{:stratum 0} completed?
  [reconstructed]
  (true? (:completed? reconstructed)))

(defn ^{:stratum 0} failed?
  [reconstructed]
  (true? (:failed? reconstructed)))

(defn ^{:stratum 0} paused?
  [reconstructed]
  (true? (:dag-paused? reconstructed)))

(defn ^{:stratum 0} extract-completed-dag-tasks
  "The ids of the tasks the `:dag/task-completed` events name, in the form
   the DAG keys its tasks by (`normalize-task-id`): a file event holds a
   UUID id as a string."
  [events]
  (->> events
       (filter #(= :dag/task-completed (:event/type %)))
       (map (comp workflow-checkpoints/normalize-task-id :dag/task-id))
       set))

(defn ^{:stratum 0} extract-completed-dag-artifacts
  [events]
  (->> events
       (filter #(= :dag/task-completed (:event/type %)))
       (mapcat #(get-in % [:dag/result :data :artifacts] []))
       vec))

(defn ^{:stratum 0} extract-completed-dag-branches
  "Each completed task's branch-registry entry, from its `:dag/task-completed`
   event: the branch it persisted, the branch its PR pushed, and the commit
   it last pushed, by task id, in the form the DAG keys its tasks by
   (`normalize-task-id`): a file event holds a UUID id as a string. A task
   that persisted no branch has `{}`, which a resume tells from a task with
   no record."
  [events]
  (into {}
        (keep (fn [event]
                (let [data (get-in event [:dag/result :data])]
                  (when (= :dag/task-completed (:event/type event))
                    [(workflow-checkpoints/normalize-task-id (:dag/task-id event))
                     (if (:task-branch data)
                       {:branch     (:task-branch data)
                        :pr-branch  (get-in data [:pr-info :branch])
                        :commit-sha (:task-commit-sha data)}
                       {})]))))
        events))

(defn ^{:stratum 0} extract-workspace-checkpoints
  "Workspace persistence records emitted at phase boundaries.

   These are the container/worktree provenance records that survive when
   a DAG task eventually fails. Completed-DAG artifacts only exist for
   successful tasks; failed repair loops still need the latest persisted
   branch or bundle so resume continues from the last real workspace
   state instead of starting from the spec base again."
  [events]
  (->> events
       (filter #(= :workspace/persisted (:event/type %)))
       (keep (fn [event]
               (let [checkpoint {:branch (:workspace/branch event)
                                 :bundle-path (:workspace/bundle-path event)
                                 :commit-sha (:workspace/commit-sha event)
                                 ;; The runner's event names these
                                 ;; :workspace/tier and :workspace/phase.
                                 :persist-tier (or (:workspace/tier event) (:workspace/persist-tier event))
                                 :env-id (:workspace/env-id event)
                                 :phase (or (:workspace/phase event) (:workflow/phase event))
                                 :timestamp (:event/timestamp event)}]
                 (when (and (:branch checkpoint)
                            (or (:bundle-path checkpoint)
                                (:commit-sha checkpoint)))
                   checkpoint))))
       vec))

(defn ^{:stratum 0} extract-dag-pause-info
  "The last `:dag/paused` event's completed task ids, in the form the DAG
   keys its tasks by (`normalize-task-id`), and its reason."
  [events]
  (when-let [pause-event (->> events
                              (filter #(= :dag/paused (:event/type %)))
                              last)]
    {:completed-task-ids (set (map workflow-checkpoints/normalize-task-id (:dag/completed-task-ids pause-event)))
     :pause-reason (:dag/pause-reason pause-event)}))

(def ^{:stratum 0} completed-outcomes
  "Phase outcomes that count as completed for resume — the phase finished its
   work, so resume trims it from the pipeline rather than re-running it.
   :success did the work; :skipped short-circuited because the work was already
   done. :failure re-runs (it is excluded); :blocked and :redirected have no
   producer yet, so they too fall outside this set and would re-run."
  #{:success :skipped})

(defn ^{:stratum 0} extract-phase-results
  [events]
  (->> events
       (filter #(= :workflow/phase-completed (:event/type %)))
       (reduce (fn [acc evt]
                 (assoc acc (:workflow/phase evt)
                        ;; Reconstruct into the canonical phase-result shape so
                        ;; one accessor reads event-reconstructed and live
                        ;; checkpoint results alike — the review verdict at the
                        ;; one canonical location [:result :output :review/decision].
                        (cond-> {:outcome (:phase/outcome evt)
                                 :duration-ms (:phase/duration-ms evt)
                                 :timestamp (:event/timestamp evt)}
                          (:phase/review-decision evt)
                          (assoc-in [:result :output :review/decision]
                                    (:phase/review-decision evt)))))
               {})))

(defn ^{:stratum 0} find-workflow-spec
  [events]
  (->> events
       (filter #(= :workflow/started (:event/type %)))
       first
       :workflow/spec))

(defn- ^{:stratum 0} ensure-reconstruction-source
  "Nil when there is something to resume from. With no checkpoint and no
   events, the unreadable checkpoint's own anomaly when there is one —
   it names the files — else a `:not-found` anomaly."
  [checkpoint-data events-dir workflow-id events raw-events unreadable-checkpoint]
  (when-not (or checkpoint-data (seq events))
    (or unreadable-checkpoint
        (anomaly/anomaly :not-found
                         (str "No events found for workflow: " workflow-id)
                         {:workflow-id workflow-id
                          :events-dir (str events-dir)
                          :raw-event-count (count raw-events)}))))

(defn- ^{:stratum 0} checkpoint-status
  [checkpoint-data]
  (get-in checkpoint-data [:machine-snapshot :execution/status]))

(defn- ^{:stratum 0} checkpoint-dag-result
  [checkpoint-data]
  (get-in checkpoint-data [:machine-snapshot :execution/dag-result]))

;; Pipeline trimming
(defn ^{:stratum 0} trim-pipeline
  "Drop the already-completed prefix from a workflow's pipeline.

   Pure: takes a workflow map with `:workflow/pipeline` and a
   collection of completed phase keywords; returns the workflow with only
   leading completed phases removed. Completed phases after the first
   incomplete phase are preserved."
  [workflow completed-phases]
  (anomaly/let-ok [_valid (schema/validate schema/TrimPipelineInput
                                           {:workflow workflow
                                            :completed-phases completed-phases}
                                           {:message "Invalid trim-pipeline input"
                                            :schema-name :workflow-resume/trim-pipeline})]
    (let [completed-set (set completed-phases)
          remaining (vec (drop-while #(completed-set (:phase %))
                                     (get workflow :workflow/pipeline [])))]
      (assoc workflow :workflow/pipeline remaining))))

;; Identity resolution
(defn- ^{:stratum 0} synthetic-dag-task-workflow-id?
  "True when the recorded workflow id is an internal DAG task workflow key,
   not a loadable top-level workflow type from the registry."
  [workflow-id]
  (and (keyword? workflow-id)
       (str/starts-with? (name workflow-id) "dag-task-")))

(defn- ^{:stratum 0} read-resume-config []
  (let [resume-config-resource "config/workflow-resume/resume.edn"]
    (if-let [resource (io/resource resume-config-resource)]
      (:workflow-resume/resume (edn/read-string (slurp resource)))
      (anomaly/anomaly :not-found
                       "Workflow resume config resource not found"
                       {:resource resume-config-resource
                        :config/error :invalid-config}))))

(defn- ^{:stratum 0} read-at-root [reader id root]
  (cond
    (anomaly/anomaly? root) root
    (nil? root) (reader id)
    :else (reader id {:checkpoint/root root})))

(defn- ^{:stratum 0} identity-marked? [record]
  (and (map? record)
       (some #(contains? record %) [:workflow/identity-digest :workflow/attempt-id
                                    :authority/fence-generation :record/binding])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} requires-controller? [manifest checkpoint events]
  (boolean (or (anomaly/anomaly? manifest)
               (seq (:event-stream/unreadable-files (meta events)))
               (identity-marked? manifest)
               (identity-marked? (:machine-snapshot checkpoint))
               (some identity-marked? events))))

(defn ^{:stratum 1} extract-completed-phases
  [events]
  (->> events
       (filter #(= :workflow/phase-completed (:event/type %)))
       (filter #(contains? completed-outcomes (:phase/outcome %)))
       (mapv :workflow/phase)))

(defn- ^{:stratum 1} reconstructed-completed?
  [by-type checkpoint-data]
  (let [status (checkpoint-status checkpoint-data)]
    (if (some? status)
      (contains? #{:completed :completed-with-warnings} status)
      (boolean (seq (get by-type :workflow/completed))))))

(defn- ^{:stratum 1} reconstructed-failed?
  [by-type checkpoint-data]
  (let [status (checkpoint-status checkpoint-data)]
    (if (some? status)
      (= :failed status)
      (boolean (seq (get by-type :workflow/failed))))))

(defn- ^{:stratum 1} restored-dag-pause-info
  [checkpoint-data events]
  (let [dag-result (checkpoint-dag-result checkpoint-data)]
    (or (when (:paused? dag-result)
          {:completed-task-ids (set (:completed-task-ids dag-result))
           :pause-reason (:pause-reason dag-result)})
        (extract-dag-pause-info events))))

(defn- ^{:stratum 1} restored-completed-dag-artifacts
  [checkpoint-data events]
  (let [dag-result (checkpoint-dag-result checkpoint-data)
        checkpoint-artifacts (vec (get dag-result :artifacts []))
        event-artifacts (extract-completed-dag-artifacts events)]
    (if (seq checkpoint-artifacts)
      checkpoint-artifacts
      event-artifacts)))

(defn- ^{:stratum 1} restored-completed-dag-branches
  "The completed tasks' registry entries: the paused DAG result's
   (`dag-execution-paused`), over those its events carry."
  [checkpoint-data events]
  (merge (extract-completed-dag-branches events)
         (get (checkpoint-dag-result checkpoint-data) :branches {})))

(defn- ^{:stratum 1} restored-workspace-checkpoint
  [events]
  (last (extract-workspace-checkpoints events)))

(def ^{:stratum 1} ^:private resume-config
  (delay (read-resume-config)))

(defn- ^{:stratum 1} restored-completed-dag-tasks
  [checkpoint-data events pause-info]
  (let [dag-result (checkpoint-dag-result checkpoint-data)
        checkpoint-task-ids (set (:completed-task-ids dag-result))
        event-task-ids (extract-completed-dag-tasks events)
        pause-task-ids (:completed-task-ids pause-info)]
    (or (not-empty checkpoint-task-ids)
        (not-empty event-task-ids)
        pause-task-ids
        #{})))

(defn ^{:stratum 1} resolve-workflow-identity
  "Resolve `{:workflow-type :workflow-version}` for a resume run.

   Preference order for `:workflow-type`:

   1. A keyword-valid identifier extracted from the recorded
      `:workflow/spec` via `candidate-workflow-type` (tries
      `:workflow-type`, `:workflow/id`, then `:name`).
   2. The `:execution/workflow-id` from the machine snapshot, unless
      it's a synthetic DAG-task key.
   3. The caller-supplied `fallback-fn` (typically a selection profile).

   Preference order for `:workflow-version`:

   1. A version the recorded `:workflow/spec` names, unless it names \"latest\".
   2. The `:execution/workflow-version` from the machine snapshot: the
      version of the definition the run loaded. A run started on
      \"latest\" resumes on the definition it ran, not a newer one whose
      phase positions no longer match its checkpointed state.
   3. \"latest\".

   Returns a `:not-found` anomaly if no source yields a loadable type.

   Arguments:
   - `reconstructed` — context map from `reconstruct-context`
   - `fallback-fn`   — 0-arity; returns a type keyword or nil

   Pre-2026-05-23: this fn did `(some-> workflow-spec :name keyword)`
   unconditionally, which produced unloadable keywords like
   `:In-flight PR / branch / task-claim registry` whenever a producer
   recorded the spec title under `:name` (observed in workflow a92b2c97,
   a 2026-05-22 dogfood run of a work spec with that title, which never
   reached main; fixed in #967). The identifier-regex gate above keeps
   the legacy path working for well-formed names while rejecting
   human-title strings."
  [reconstructed fallback-fn]
  (anomaly/let-ok [_valid (schema/validate schema/ResolveWorkflowIdentityInput
                                           {:reconstructed reconstructed
                                            :fallback-fn fallback-fn}
                                           {:message "Invalid resolve-workflow-identity input"
                                            :schema-name :workflow-resume/resolve-workflow-identity})]
    (let [workflow-spec (:workflow-spec reconstructed)
          machine-snapshot (:machine-snapshot reconstructed)
          workflow-id-from-snapshot (:execution/workflow-id machine-snapshot)
          workflow-type (or (definition/candidate-workflow-type workflow-spec)
                            (when-not (synthetic-dag-task-workflow-id? workflow-id-from-snapshot)
                              workflow-id-from-snapshot)
                            (fallback-fn))
          workflow-version (or (definition/named-version workflow-spec)
                               (:execution/workflow-version machine-snapshot)
                               "latest")]
      (if workflow-type
        {:workflow-type workflow-type
         :workflow-version workflow-version}
        (anomaly/anomaly :not-found
                         "Could not resolve a workflow type for resume"
                         {:operation :resume-workflow
                          :workflow-spec workflow-spec})))))

;------------------------------------------------------------------------------ Layer 2

;; Context reconstruction
(defn ^{:stratum 2} reconstruct-context
  "Build a complete resume-context map from a workflow id's events.

   Arguments:
   - `events-dir`  — base directory (e.g. `~/.miniforge/events`)
   - `workflow-id` — UUID string of the original run

   Returns a map with:
     :phase-results        — {phase → {:outcome :duration-ms :timestamp}}
     :completed-phases     — vector of phase keywords in order
     :workflow-spec        — original spec from :workflow/started
     :workflow-id          — canonical id (either from event or the arg)
     :completed?           — true if :workflow/completed emitted
     :failed?              — true if :workflow/failed emitted
     :event-count          — int (count of events that passed shape validation)
     :completed-dag-tasks  — set of DAG task IDs that succeeded
     :completed-dag-artifacts — recovered artifacts from completed DAG tasks
     :completed-dag-branches — completed tasks' branch-registry entries, by id
     :dag-paused?          — boolean
     :dag-pause-reason     — keyword or nil
     :resume/requires-controller? — any identity marker forbids host execution
     :checkpoint-read-failures — vector of anomalies, one per checkpoint
                             file that exists but could not be read;
                             what it held was not restored

   Returns a `:not-found` anomaly if no valid events exist for the
   workflow, or the checkpoint's own anomaly when it could not be read
   and there are no events either. Events that fail shape validation
   (missing or non-keyword `:event/type`) are silently dropped at the
   boundary."
  [events-dir workflow-id]
  (anomaly/let-ok [policy @resume-config
                   _valid (schema/validate schema/ReconstructContextInput
                                           {:events-dir events-dir
                                            :workflow-id workflow-id}
                                           {:message "Invalid reconstruct-context input"
                                            :schema-name :workflow-resume/reconstruct-context})]
    (let [root (workflow-checkpoints/run-checkpoint-root workflow-id events-dir)
          loaded (read-at-root workflow-checkpoints/load-checkpoint-data workflow-id root)
          unreadable-checkpoint (when (anomaly/anomaly? loaded) loaded)
          checkpoint-data (when-not unreadable-checkpoint loaded)
          read-failures (or (get-in unreadable-checkpoint [:anomaly/data :checkpoint/read-failures])
                            (get checkpoint-data :checkpoint/read-failures []))
          raw-events (or (es/read-workflow-events-by-id events-dir workflow-id) [])
          events (vec (filter schema/valid-event? raw-events))]
      (anomaly/let-ok [_source (ensure-reconstruction-source checkpoint-data
                                                             events-dir
                                                             workflow-id
                                                             events
                                                             raw-events
                                                             unreadable-checkpoint)]
        (let [by-type (group-by :event/type events)
              event-results (extract-phase-results events)
              phase-results (if checkpoint-data (:phase-results checkpoint-data) event-results)
              completed-phases (completion/phases policy checkpoint-data events event-results phase-results)
              workflow-spec (find-workflow-spec events)
              started-event (first (get by-type :workflow/started))
              machine-snapshot (:machine-snapshot checkpoint-data)
              completed? (reconstructed-completed? by-type checkpoint-data)
              failed? (reconstructed-failed? by-type checkpoint-data)
              dag-pause-info (restored-dag-pause-info checkpoint-data events)
              completed-dag-tasks (restored-completed-dag-tasks checkpoint-data events dag-pause-info)
              completed-dag-artifacts (restored-completed-dag-artifacts checkpoint-data events)
              completed-dag-branches (restored-completed-dag-branches checkpoint-data events)
              workspace-checkpoint (restored-workspace-checkpoint events)
              manifest (or (:manifest checkpoint-data)
                           (read-at-root workflow-checkpoints/read-checkpoint-manifest workflow-id root))
              controller? (or (some? unreadable-checkpoint)
                              (requires-controller? manifest checkpoint-data raw-events))]
          {:phase-results phase-results
           :completed-phases completed-phases
           :workflow-spec workflow-spec
           :workflow-id (or (:execution/id machine-snapshot)
                            (:workflow/id started-event)
                            workflow-id)
           :completed? completed?
           :failed? failed?
           :event-count (count events)
           :completed-dag-tasks completed-dag-tasks
           :completed-dag-artifacts completed-dag-artifacts
           :completed-dag-branches completed-dag-branches
           :workspace-checkpoint workspace-checkpoint
           :dag-paused? (boolean dag-pause-info)
           :dag-pause-reason (:pause-reason dag-pause-info)
           :machine-snapshot machine-snapshot
           :resume/requires-controller? controller?
           :resume/checkpoint-root (when (string? root) root)
           :checkpoint-manifest (:manifest checkpoint-data)
           :checkpoint-read-failures read-failures})))))
