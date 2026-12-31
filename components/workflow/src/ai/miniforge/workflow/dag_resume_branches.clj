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
(ns ai.miniforge.workflow.dag-resume-branches
  "The branch-registry entries a resume restores from a paused DAG's
   checkpoint, so a resumed task forks from the parents that finished in
   an earlier attempt."
  (:require
   [ai.miniforge.workflow.checkpoint-store :as checkpoint-store]
   [ai.miniforge.workflow.dag-resilience :as dag-resilience]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} resume-records
  "The records of earlier attempts' tasks a resumed DAG uses: CONTEXT's
   :pre-completed-branches of the tasks in its :pre-completed-ids. A task
   the resume runs again, as after a rewind to the plan, has none, so its
   new run decides its branch. Every reader of a resume's records reads
   them here: the registry's seeding, the missing-record check and the
   pause's record."
  [context]
  (select-keys (get context :pre-completed-branches {}) (get context :pre-completed-ids #{})))

(defn ^{:stratum 0} checkpoint-branches
  "The completed tasks' registry entries the paused DAG result in
   WORKFLOW-ID's checkpoint holds (`dag-execution-paused`), by task id, or
   an empty map."
  [workflow-id opts]
  (get-in (checkpoint-store/load-checkpoint-data workflow-id opts)
          [:machine-snapshot :execution/dag-result :branches]
          {}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resume-context
  "`dag-resilience/resume-context` with `:pre-completed-branches`: the
   checkpoint's entries for a resumed DAG, an empty map otherwise."
  ([workflow-id]
   (resume-context workflow-id {}))
  ([workflow-id opts]
   (let [context (dag-resilience/resume-context workflow-id opts)]
     (assoc context :pre-completed-branches
            (if (:resumed? context) (checkpoint-branches workflow-id opts) {})))))
