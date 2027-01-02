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
(ns ai.miniforge.phase-software-factory.review-task
  "The reviewer's task, built from the execution context: the implement
   artifact (from the phase result, or rebuilt from the worktree), the
   change's diff against its base, the verify summary, knowledge context,
   behavior addendum and Codex landings.
   Split out of `review` (rule 210 layer budget)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.capsule-checkout :as capsule-checkout]
   [ai.miniforge.phase-software-factory.codex-pin :as codex-pin]
   [ai.miniforge.phase-software-factory.knowledge-helpers :as kb-helpers]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.task-base :as task-base]
   [ai.miniforge.phase-software-factory.task-criteria :as task-criteria]
   [ai.miniforge.agent.interface :as agent]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unscoped-input-refusal
  "An `:invalid-input` anomaly when INPUT, a run's input, declares no review
   scope; nil when it declares one. `build-review-task` takes the review's
   scope from the intent's `:scope` and a DAG task's `:files-in-scope`, and
   the reviewer refuses a task with neither, so a run without one would
   spend every phase before review and then fail there. The review
   interceptor declares this as its `:refuse-input`, which the runner
   checks when it admits a fresh run."
  [input]
  (when-not (agent/declared-review-scope {:task/intent (:intent input)
                                          :task/files-in-scope (:files-in-scope input)})
    (anomaly/anomaly :invalid-input (messages/t :review/scope-missing) {:phase :review})))

(defn- ^{:stratum 0} rehydrate-from-paths
  "Reconstitute `:code/files` for an outer-artifact that was persisted as
   paths-only metadata by `lightweight-curated-artifact`.

   The implement phase boundary commits dirty work onto the task branch
   immediately after `leave-implement`, so by the time review runs the
   worktree is clean at HEAD and `git status --porcelain` reports
   nothing — the prior fallback (`collect-written-files (empty-snapshot)
   worktree-path`) returned an empty `:code/files` and the reviewer
   reported 'no files were created in the worktree' even though the
   committed branch had everything (observed: codex/event-log-tool-
   visibility dogfood, 2026-05-04). Reading the recorded paths off disk
   is cheap, deterministic, and avoids re-running git plumbing. A governed
   run (`capsule`) reads them from the capsule's checkout, which the agent
   edited; the host worktree still holds the base. There, a file it cannot
   read whole returns `capsule-checkout/rehydrate-files`'s anomaly."
  [outer-artifact worktree-path capsule]
  (when-let [paths (and outer-artifact
                        (or capsule worktree-path)
                        (seq (:code/file-paths outer-artifact)))]
    (let [actions (:code/file-actions outer-artifact)
          files   (if capsule
                    (capsule-checkout/rehydrate-files capsule paths actions)
                    (try
                      (agent/rehydrate-files worktree-path paths actions)
                      (catch Exception _ nil)))]
      (cond
        (anomaly/anomaly? files) files
        (seq files) (assoc outer-artifact :code/files files)))))

(defn- ^{:stratum 0} changed-file-paths
  "The distinct paths of the files implement changed: those `:code/files`
   carries and those `:code/file-paths` records (a rehydrated artifact has
   both). Review filters its rules by them."
  [artifact]
  (into [] (distinct) (concat (keep :path (:code/files artifact))
                              (:code/file-paths artifact))))

(defn- ^{:stratum 0} build-verify-review-input
  "Build a stable verify summary for the reviewer prompt from the full verify phase result."
  [verify-phase-result]
  (when verify-phase-result
    {:phase/status (get verify-phase-result :status)
     :result/status (get-in verify-phase-result [:result :status])
     :summary (or (get-in verify-phase-result [:result :summary])
                  (get-in verify-phase-result [:result :output :summary]))
     :metrics (get verify-phase-result :metrics
                   (get-in verify-phase-result [:result :metrics]))}))

(defn- ^{:stratum 0} carries-files?
  "True when M carries implement's files: any :code/files for a host run,
   a non-empty one for a governed run (`capsule`), where an empty one would
   send the reviewer a change it has not seen."
  [capsule m]
  (if capsule
    (boolean (seq (:code/files m)))
    (boolean (:code/files m))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolve-implement-artifact
  "Resolve the implement-phase artifact using ordered strategies, from
   most-direct (full content already in the result) to last-resort
   (rebuild from the worktree).

   1. Lightweight outer artifact (paths-only) — read content from disk
      using `:code/file-paths` so review sees what landed even though
      the phase-boundary persist already cleaned the worktree.
   2. Outer `:artifact` already includes `:code/files`.
   3. Inner result's `:artifact` already includes `:code/files`.
   4. Result map IS the artifact (has `:code/files`).
   5. Inner result's `:output` includes `:code/files`.
   6. Metadata-only outer artifact merged over a worktree
      git-status snapshot (legacy fallback).
   7. Worktree git-status snapshot alone (env-promotion model).

   A governed run reads 1 from the capsule's checkout, and returns its
   anomaly when a recorded file cannot be read whole there. It skips 6
   and 7: they read the host worktree, which holds the base. With none of
   1-5, it returns a :not-found anomaly: a reviewer handed no files would
   judge a change it has not seen."
  [implement-phase-result ctx]
  (let [outer-artifact     (:artifact implement-phase-result)
        inner-artifact     (get-in implement-phase-result [:result :artifact])
        inner-output       (get-in implement-phase-result [:result :output])
        worktree-path      (task-base/worktree-path ctx)
        capsule            (capsule-checkout/capsule-target ctx worktree-path)
        worktree-artifact  (when (and worktree-path (not capsule))
                             (or (agent/collect-worktree-files worktree-path (task-base/base-refs ctx))
                                 (agent/collect-written-files (agent/empty-snapshot)
                                                              worktree-path)))]
    (or
     (rehydrate-from-paths outer-artifact worktree-path capsule)
     (when (carries-files? capsule outer-artifact)         outer-artifact)
     (when (carries-files? capsule inner-artifact)         inner-artifact)
     (when (carries-files? capsule implement-phase-result) implement-phase-result)
     (when (carries-files? capsule inner-output)           inner-output)
     (when (and outer-artifact worktree-artifact)
       (merge worktree-artifact outer-artifact))
     worktree-artifact
     (when capsule
       (anomaly/anomaly :not-found (messages/t :capsule/no-recorded-files) {})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} build-review-task
  "Build the task map for the reviewer agent from execution context.

   The reviewer now receives the same `:task/behavior-addendum` that
   implement does — produced by `phase/load-and-filter-behaviors`
   from rules that target `:review` AND carry `:rule/agent-behavior`
   or `:rule/knowledge-content` (rules with neither field, or whose
   context filter excludes the current task, are not appended). Rules are
   filtered by the changed files' paths, so glob-scoped rules apply. This
   closes the gap where reviewer was applying generic 'is this good?'
   judgment instead of checking against the rules the standards pack
   surfaces for review-phase consumers.

   Returns {:task task-map :rules-manifest manifest-or-nil}, plus
   :refusal, the anomaly, when a governed run's recorded files cannot be
   read whole from its capsule (`resolve-implement-artifact`): the reviewer is
   not to judge part of the change."
  [ctx]
  (let [input (get-in ctx [:execution/input])
        implement-phase-result (get-in ctx [:execution/phase-results :implement])
        verify-phase-result (get-in ctx [:execution/phase-results :verify])
        {:keys [formatted manifest]} (kb-helpers/inject-with-manifest
                                      (:knowledge-store ctx) :reviewer (get input :tags []))
        artifact (resolve-implement-artifact implement-phase-result ctx)
        ;; Thesium Codex push delivery for the reviewer (SPEC §7.3): rendered
        ;; landings as a prompt section — the quality-signals board, because a
        ;; reviewer IS a quality signal deciding whether to trust itself.
        codex-outcome (codex-pin/landings-outcome :review (get-in ctx [:execution/logger]))
        codex-landings (:text codex-outcome)
        changed-paths (changed-file-paths artifact)
        diff (task-base/base-diff artifact ctx changed-paths)
        criteria (task-criteria/from-input input)
        behavior-addendum (phase/load-and-filter-behaviors
                           :review {:task     {:task/intent (:intent input)}
                                    :artifact {:artifact/paths changed-paths}})
        task (cond-> {:task/id (random-uuid)
                      :task/type :review
                      :task/description (:description input)
                      :task/title (:title input)
                      :task/intent (:intent input)
                      :task/constraints (:constraints input)
                      :task/artifact artifact
                      :task/tests (build-verify-review-input verify-phase-result)}
               ;; DAG sub-workflows carry per-task scope at `:files-in-scope`
               ;; (set by `dag-orchestrator/task-sub-input`); pass it through so
               ;; the reviewer agent's `effective-review-scope`
               ;; (in `ai.miniforge.agent.reviewer`, not the `agent` interface
               ;; alias above) can prefer it over the broader spec-level
               ;; `:scope` nested in intent.
               (seq (:files-in-scope input))
               (assoc :task/files-in-scope (vec (:files-in-scope input)))
               criteria
               (assoc :task/acceptance-criteria criteria)
               (task-criteria/spec-criteria? input)
               (assoc :task/criteria-evidence? true)
               (seq (:task/other-plan-tasks input))
               (assoc :task/other-plan-tasks (vec (:task/other-plan-tasks input)))
               formatted
               (assoc :task/knowledge-context formatted)
               behavior-addendum
               (assoc :task/behavior-addendum behavior-addendum)
               codex-landings
               (assoc :task/codex-landings codex-landings)
               ;; Lets the reviewer tell the change's code from the base's.
               diff
               (assoc :task/base-diff diff)
               ;; Implement's gates passed with these; a warning never
               ;; denies, so review is where one is judged against the code.
               (seq (:phase/gate-warnings implement-phase-result))
               (assoc :task/gate-warnings (vec (:phase/gate-warnings implement-phase-result))))]
    (cond-> {:task task
             :rules-manifest manifest
             :codex-outcome codex-outcome}
      (anomaly/anomaly? artifact) (assoc :refusal artifact))))
