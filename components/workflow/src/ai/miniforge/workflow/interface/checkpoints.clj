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
(ns ai.miniforge.workflow.interface.checkpoints
  "Workflow checkpointing and resume data APIs."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.workflow.checkpoint-recovery :as recovery]
   [ai.miniforge.workflow.checkpoint-store :as checkpoint-store]
   [ai.miniforge.workflow.checkpoint-store-gc :as gc]
   [ai.miniforge.workflow.schemas :as schemas]
   [ai.miniforge.workflow.task-id :as task-id]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} checkpoint-present?
  "True when anything is stored under a run's checkpoint directory."
  checkpoint-store/checkpoint-present?)

(def ^{:stratum 0} run-checkpoint-root
  "Resolve a run UUID string and events directory to the recorded root. Refuse conflicting roots."
  gc/resume-checkpoint-root)

(def ^{:stratum 0} read-checkpoint-manifest
  "Read the manifest independently of the snapshot. Return nil for absence or an anomaly on read failure."
  checkpoint-store/read-checkpoint-manifest)

(defn ^{:stratum 0} load-checkpoint-data
  "Load checkpoint data and validate it at the public boundary. An
   unreadable checkpoint comes back as the store's anomaly, unvalidated:
   it is a report about files on disk, not checkpoint data."
  ([workflow-run-id]
   (load-checkpoint-data workflow-run-id {}))
  ([workflow-run-id opts]
   (let [loaded (checkpoint-store/load-checkpoint-data workflow-run-id opts)]
     (if (anomaly/anomaly? loaded)
       loaded
       (some-> loaded schemas/validate-checkpoint-data!)))))

(def ^{:stratum 0} normalize-task-id
  "A recorded DAG task id in the form the DAG keys its tasks by: a UUID
   string as its UUID, anything else as it is."
  task-id/normalize-task-id)

(def ^{:stratum 0} pin-checkpoint!
  "Pin a run's checkpoint so the checkpoint GC keeps it."
  checkpoint-store/pin-checkpoint!)

(def ^{:stratum 0} inspect-current-checkpoint-reference!
  "Read the current committed generation on a qualified checkpoint root.
   Return an inspection reference only. Neither a digest nor the manifest
   timestamp authenticates the writer, verifies workspace state, or proves
   publication preceded stop. The reference cannot authorize recovery.
   Interrupted lock waits preserve the interrupt flag and return an
   :unavailable anomaly, whether waiting on a process or file lock."
  recovery/current-published-reference!)
