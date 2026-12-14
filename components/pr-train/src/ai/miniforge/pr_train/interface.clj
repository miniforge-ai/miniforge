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
(ns ai.miniforge.pr-train.interface
  "Public API for the pr-train component.
   Manages linked PR trains with coordinated state and merge ordering."
  (:require
   [ai.miniforge.pr-train.core :as core]
   [ai.miniforge.pr-train.schema :as schema]
   [ai.miniforge.pr-train.state :as state]
   [ai.miniforge.pr-train.readiness :as readiness]
   [ai.miniforge.pr-train.risk :as risk]
   [ai.miniforge.pr-train.tiers :as tiers]))

;------------------------------------------------------------------------------ Layer 0

;; Protocol and schema re-exports
(def ^{:stratum 0} PRTrainManager
  "Protocol governing PR train management: lifecycle, state sync, queries,
   merge actions, rollback, and evidence generation. Implemented by the
   in-memory manager returned from create-manager."
  core/PRTrainManager)

;; Schema re-exports
(def ^{:stratum 0} TrainPR
  "Malli :map schema for an individual PR within a train (repo, number, url,
   branch, title, status, merge-order, depends-on/blocks vectors, ci-status,
   optional gate-results, intent, and Tier 2 governance fields)."
  schema/TrainPR)

(def ^{:stratum 0} PRTrain
  "Malli :map schema for a complete PR train: identity, status, the :train/prs
   vector, computed aggregate state (blocking-prs, ready-to-merge, progress),
   optional rollback plan and evidence reference, and timestamps."
  schema/PRTrain)

(def ^{:stratum 0} EvidenceBundle
  "Malli :map schema for a train's complete evidence bundle: id, train-id,
   created-at, per-PR evidence vector, summary, and miniforge-version."
  schema/EvidenceBundle)

(def ^{:stratum 0} GateResult
  "Malli :map schema for a single gate check result: gate id, type, passed?
   boolean, and optional message, details, and timestamp."
  schema/GateResult)

(def ^{:stratum 0} TaskIntent
  "Malli :map schema for semantic intent attached to a PR: intent type plus
   optional invariants, forbidden-actions, and required-evidence vectors."
  schema/TaskIntent)

(def ^{:stratum 0} Progress
  "Malli :map schema for a train progress summary: :total, :merged, :approved,
   :pending, and :failed counts."
  schema/Progress)

(def ^{:stratum 0} RollbackPlan
  "Malli :map schema for a train rollback plan: trigger, action, optional
   checkpoint PR number, and the prs-to-revert vector."
  schema/RollbackPlan)

;; Enum value sets
(def ^{:stratum 0} pr-statuses
  "Vector of the possible PR status keywords, ordered :draft through :failed."
  schema/pr-statuses)

(def ^{:stratum 0} train-statuses
  "Vector of the possible train status keywords, ordered :drafting through
   :abandoned."
  schema/train-statuses)

(def ^{:stratum 0} ci-statuses
  "Vector of the possible CI status keywords: :pending :running :passed
   :failed :skipped."
  schema/ci-statuses)

(def ^{:stratum 0} rollback-triggers
  "Vector of the keywords that can trigger a rollback: :ci-failure
   :gate-failure :manual :timeout."
  schema/rollback-triggers)

(def ^{:stratum 0} evidence-types
  "Vector of the evidence artifact type keywords (e.g. :terraform-plan,
   :ci-log, :gate-results, :approval-record)."
  schema/evidence-types)

;; State machine re-exports
(def ^{:stratum 0} train-transitions
  "Map of train status keyword to the set of statuses it may transition to."
  state/train-transitions)

(def ^{:stratum 0} pr-transitions
  "Map of PR status keyword to the set of statuses it may transition to."
  state/pr-transitions)

;; Manager creation
(def ^{:stratum 0} create-manager
  "Create a new PR train manager.

   Returns an InMemoryPRTrainManager instance."
  core/create-manager)

;; Train lifecycle
(defn ^{:stratum 0} create-train
  "Create a new PR train linked to a repo DAG.

   Returns train-id (UUID)."
  [manager name dag-id description]
  (core/create-train manager name dag-id description))

(defn ^{:stratum 0} add-pr
  "Add a PR to the train.

   Returns updated train or nil if train not found."
  [manager train-id repo pr-number url branch title]
  (core/add-pr manager train-id repo pr-number url branch title))

(defn ^{:stratum 0} remove-pr
  "Remove a PR from the train.

   Returns updated train or nil if train/PR not found."
  [manager train-id pr-number]
  (core/remove-pr manager train-id pr-number))

(defn ^{:stratum 0} link-prs
  "Auto-compute depends-on/blocks relationships.

   Returns updated train."
  [manager train-id]
  (core/link-prs manager train-id))

(defn ^{:stratum 0} link-prs-from-dag
  "Link PR dependencies based on actual DAG topology.

   Arguments:
   - manager: PRTrainManager
   - train-id: Train UUID
   - dag-deps-map: {task-id #{dep-task-id ...}} — the original DAG edges
   - task-to-pr-map: {task-id pr-number}

   Independent DAG tasks produce independent PRs.
   Returns updated train."
  [manager train-id dag-deps-map task-to-pr-map]
  (core/link-prs-from-dag manager train-id dag-deps-map task-to-pr-map))

;; State management
(defn ^{:stratum 0} sync-pr-status
  "Update status for all PRs from external source.

   Returns updated train."
  [manager train-id status-map]
  (core/sync-pr-status manager train-id status-map))

(defn ^{:stratum 0} update-pr-status
  "Update status for a single PR.

   Returns updated train or nil if invalid transition."
  [manager train-id pr-number new-status]
  (core/update-pr-status manager train-id pr-number new-status))

(defn ^{:stratum 0} update-pr-ci-status
  "Update CI status for a single PR.

   Returns updated train."
  [manager train-id pr-number ci-status]
  (core/update-pr-ci-status manager train-id pr-number ci-status))

;; Queries
(defn ^{:stratum 0} get-train
  "Retrieve a train by ID.

   Returns full PRTrain map or nil if not found."
  [manager train-id]
  (core/get-train manager train-id))

(defn ^{:stratum 0} get-blocking
  "Return PRs that are blocking train progress.

   Returns vector of PR numbers sorted by merge order."
  [manager train-id]
  (core/get-blocking manager train-id))

(defn ^{:stratum 0} get-ready-to-merge
  "Return PRs that can merge now.

   Returns vector of PR numbers sorted by merge order."
  [manager train-id]
  (core/get-ready-to-merge manager train-id))

(defn ^{:stratum 0} get-progress
  "Return progress summary.

   Returns {:total :merged :approved :pending :failed}."
  [manager train-id]
  (core/get-progress manager train-id))

;; Merge actions
(defn ^{:stratum 0} merge-next
  "Mark the next ready PR as merging; with `expected-pr`, only when that PR
   is the next ready one. Reading the next PR and marking it are one atomic
   update, so concurrent calls never mark the same PR.

   Returns {:pr-number :train} or nil if no PR was marked."
  ([manager train-id]
   (core/merge-next manager train-id))
  ([manager train-id expected-pr]
   (core/merge-next manager train-id expected-pr)))

(defn ^{:stratum 0} complete-merge
  "Mark a PR merge as complete.

   Returns updated train."
  [manager train-id pr-number]
  (core/complete-merge manager train-id pr-number))

(defn ^{:stratum 0} fail-merge
  "Mark a PR merge as failed.

   Returns updated train."
  [manager train-id pr-number reason]
  (core/fail-merge manager train-id pr-number reason))

;; Train control
(defn ^{:stratum 0} pause-train
  "Pause all train activity.

   Returns updated train."
  [manager train-id reason]
  (core/pause-train manager train-id reason))

(defn ^{:stratum 0} resume-train
  "Resume paused train.

   Returns updated train."
  [manager train-id]
  (core/resume-train manager train-id))

(defn ^{:stratum 0} rollback
  "Plan rollback: compute which PRs to revert.

   Returns updated train with :train/rollback-plan set."
  [manager train-id trigger reason]
  (core/rollback manager train-id trigger reason))

(defn ^{:stratum 0} abandon-train
  "Mark train as abandoned.

   Returns updated train."
  [manager train-id reason]
  (core/abandon-train manager train-id reason))

;; Evidence
(defn ^{:stratum 0} generate-evidence-bundle
  "Collect and bundle all evidence artifacts.

   Returns EvidenceBundle."
  [manager train-id]
  (core/generate-evidence-bundle manager train-id))

(defn ^{:stratum 0} get-evidence-bundle
  "Retrieve evidence bundle by ID.

   Returns EvidenceBundle or nil if not found."
  [manager bundle-id]
  (core/get-evidence-bundle manager bundle-id))

;; Utility functions
(def ^{:stratum 0} list-trains
  "List all trains in a manager."
  core/list-trains)

(def ^{:stratum 0} find-trains-by-status
  "Find trains with a given status."
  core/find-trains-by-status)

(def ^{:stratum 0} find-trains-by-dag
  "Find trains using a specific DAG."
  core/find-trains-by-dag)

(def ^{:stratum 0} train-contains-pr?
  "Check if a train contains a specific PR."
  core/train-contains-pr?)

(def ^{:stratum 0} get-pr-from-train
  "Get a PR from a train."
  core/get-pr-from-train)

;; State machine queries
(defn ^{:stratum 0} valid-train-transition?
  "Check if a train status transition is valid."
  [from-status to-status]
  (state/valid-train-transition? from-status to-status))

(defn ^{:stratum 0} valid-pr-transition?
  "Check if a PR status transition is valid."
  [from-status to-status]
  (state/valid-pr-transition? from-status to-status))

(defn ^{:stratum 0} ready-to-merge?
  "Check if a PR is ready to merge within a train context."
  [train pr]
  (state/ready-to-merge? train pr))

;; Readiness scoring (N9)
(def ^{:stratum 0} compute-readiness-score
  "Compute weighted readiness score for a PR in a train. Returns double in [0.0, 1.0]."
  readiness/compute-readiness-score)

(def ^{:stratum 0} explain-readiness
  "Explain readiness score breakdown. Returns map with :readiness/score, :readiness/factors."
  readiness/explain-readiness)

;; Risk assessment (N9)
(def ^{:stratum 0} assess-risk
  "Assess overall risk for a PR. Returns {:risk/score :risk/level :risk/factors}."
  risk/assess-risk)

;; Automation tiers (N9)
(def ^{:stratum 0} get-automation-tier
  "Get effective automation tier for a repository."
  tiers/get-automation-tier)

(def ^{:stratum 0} tier-allows?
  "Check if a tier allows a specific operation given readiness and risk."
  tiers/tier-allows?)

(def ^{:stratum 0} can-auto-approve?
  "Check if a PR can be auto-approved."
  tiers/can-auto-approve?)

(def ^{:stratum 0} can-auto-merge?
  "Check if a PR can be auto-merged."
  tiers/can-auto-merge?)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merge-all-ready
  "Get all PRs ready to merge in order.

   Returns vector of PR numbers."
  [manager train-id]
  (get-ready-to-merge manager train-id))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def mgr (create-manager))
  (def dag-id (random-uuid))
  (def train-id (create-train mgr "Add Authentication" dag-id "Auth feature"))
  (add-pr mgr train-id "acme/terraform-modules" 100
          "https://github.com/acme/terraform-modules/pull/100"
          "feat/auth" "Add Cognito module")
  (add-pr mgr train-id "acme/terraform-live" 200
          "https://github.com/acme/terraform-live/pull/200"
          "feat/auth" "Deploy Cognito")
  (link-prs mgr train-id)
  (update-pr-status mgr train-id 100 :open)
  (update-pr-status mgr train-id 100 :reviewing)
  (update-pr-status mgr train-id 100 :approved)
  (update-pr-ci-status mgr train-id 100 :passed)
  (get-ready-to-merge mgr train-id)
  (merge-next mgr train-id)
  (complete-merge mgr train-id 100)
  (get-progress mgr train-id)
  (generate-evidence-bundle mgr train-id)
  :end)
