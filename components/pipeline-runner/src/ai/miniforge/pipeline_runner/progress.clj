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
(ns ai.miniforge.pipeline-runner.progress
  "What a run has done so far, as a value, and how a stage's result changes
   it. The run atom of the DAG executor says which stage is next; this says
   what the stages that ended left behind."
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.pipeline-runner.connector-stage :refer [cursor-entry]]
            [ai.miniforge.pipeline-runner.publication :refer [rejected-upstream]]
            [ai.miniforge.pipeline-runner.recovery :refer [due-records rejections-not-lifted]]
            [ai.miniforge.pipeline-runner.spawn :refer [inject-spawned-stages!]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} begin
  "The progress of a run of `stages` that has not started:
   :stages {stage-id stage-def}, spawned ones included once they exist;
   :stage-outputs {stage-id records}; :stage-runs the results of the stages
   that ended, in that order, without their records and cursors; and
   :cursors {stage-id cursor-entry}."
  [stages]
  (let [by-id (into {} (map (juxt :stage/id identity)) stages)]
    {:stages        by-id
     :stage-outputs {}
     :stage-runs    []
     :cursors       {}}))

(defn- ^{:stratum 0} produced-upstream
  "[stage-name records] for each stage that `stage-def` lists as a
   dependency and that produced records, in the order it lists them."
  [{:keys [stages stage-outputs]} stage-def]
  (for [dep-id (distinct (:stage/dependencies stage-def))
        :let   [records (get stage-outputs dep-id)]
        :when  records]
    [(get-in stages [dep-id :stage/name]) records]))

(defn- ^{:stratum 0} into-dataset
  [datasets [stage-name records]]
  (update datasets stage-name (fnil into []) records))

(defn- ^{:stratum 0} without-held
  "`inputs` without the records that `held` names, the rejections of an
   earlier run that still hold: the stage that made them would have kept
   them from the stage that reads these."
  [inputs record-id held]
  (let [open (partial due-records record-id (complement (into #{} (map :record/id) held)))]
    (-> inputs (update :records open) (update :datasets update-vals open))))

(defn- ^{:stratum 0} names-by-family
  "The names of the publish stages and of the validate stages in
   `stages`, {family #{name}}."
  [stages]
  (-> (group-by :stage/family (vals stages))
      (select-keys [:publish :validate])
      (update-vals #(into #{} (map :stage/name) %))))

(defn- ^{:stratum 0} with-spawned!
  "`stages` with the children that `result` lists under :stage/spawns. They
   join the run atom too, as tasks that wait for stage `stage-id`."
  [run-atom stages stage-id result]
  (let [children (:stage/spawns result)]
    (if (seq children) (inject-spawned-stages! run-atom stages children stage-id) stages)))

(defn- ^{:stratum 0} stage-run
  [stage-def result]
  (-> (dissoc result :records :cursor)
      (assoc :stage/dependencies (vec (:stage/dependencies stage-def)))))

(defn- ^{:stratum 0} ended
  [progress failed?]
  (-> progress (update :stages vals) (assoc :failed? failed?)))

(defn ^{:stratum 0} start-task!
  "Mark the task of stage `stage-id` as running."
  [run-atom stage-id]
  (dag/transition-task! run-atom stage-id :ready nil)
  (dag/transition-task! run-atom stage-id :running nil))

(defn- ^{:stratum 0} skip-remaining-tasks!
  [run-atom]
  (doseq [[task-id task] (:run/tasks @run-atom)
          :when (= :pending (:task/status task))]
    (dag/transition-task! run-atom task-id :skipped nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} collect-inputs
  "What the stages upstream of `stage-def` produced: the :records, in the
   order the stage lists those stages, and the same records by stage name
   under :datasets; and the records that their rules rejected. Stages
   spawned by different parents may share a name, and then share a dataset."
  [{:keys [stages stage-runs] :as progress} stage-def]
  (let [produced (produced-upstream progress stage-def)
        datasets (reduce into-dataset {} produced)
        records  (into [] (mapcat second) produced)
        rejected (rejected-upstream stages stage-runs (:stage/id stage-def))]
    {:datasets           datasets
     :records            records
     :quality/rejections rejected}))

(defn ^{:stratum 1} naming-stages
  "`context` with the names of the run's publish stages and validate stages,
   when records have ids: a spawned stage of either family needs a name of
   its own then."
  [{:keys [stages]} context]
  (cond-> context
    (:pipeline/record-id context) (assoc :pipeline/stage-names (names-by-family stages))))

(defn- ^{:stratum 1} settle-task!
  "End the task of stage `stage-id`. A stage that did not complete (failed
   or cancelled) fails its task and skips the remaining tasks."
  [run-atom stage-id result]
  (if (= :completed (:status result))
    (dag/mark-completed! run-atom stage-id nil)
    (do
      (dag/mark-failed! run-atom stage-id {:reason (:error-message result)} nil)
      (skip-remaining-tasks! run-atom))))

(defn ^{:stratum 1} finish
  "What a run leaves once every task of `run-atom` is terminal: `progress`
   with its stages as a list, spawned ones included, and whether a task
   failed under :failed?."
  [run-atom progress]
  (ended progress (boolean (seq (:run/failed @run-atom)))))

(defn ^{:stratum 1} give-up!
  "End a run that has tasks pending and none ready: skip those tasks, and
   return what `finish` does, as a failed run."
  [run-atom progress]
  (skip-remaining-tasks! run-atom)
  (ended progress true))

(defn ^{:stratum 1} halt
  "End a run whose `progress` has :halted, the anomaly that its journal gave:
   return what `finish` does, as a failed run. Its tasks stay as they are."
  [progress]
  (ended progress true))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} inputs
  "What `stage-def` reads: what the stages before it produced and rejected,
   and the rejections of the run that `context` goes on from that still
   hold, without the records those name."
  [{:keys [stages stage-outputs stage-runs] :as progress} context stage-def]
  (let [held (rejections-not-lifted context stages stage-def stage-outputs stage-runs)]
    (cond-> (update (collect-inputs progress stage-def) :quality/rejections into held)
      (seq held) (without-held (:pipeline/record-id context) held))))

(defn ^{:stratum 2} advance!
  "`progress` after the running stage `stage-id` ended with `result`. Its
   stage run lists the stages it waited for under :stage/dependencies,
   children spawned during the run included.

   The children the result lists under :stage/spawns join the run atom and
   :stages before the stage's own task ends. So they depend on a task that
   is there, and become ready once it completes."
  [run-atom {:keys [stages] :as progress} stage-id {:keys [records cursor] :as result}]
  (let [stage-def (get stages stage-id)
        stages    (with-spawned! run-atom stages stage-id result)
        ended-run (stage-run stage-def result)]
    (settle-task! run-atom stage-id result)
    (cond-> (-> progress (assoc :stages stages) (update :stage-runs conj ended-run))
      records (assoc-in [:stage-outputs stage-id] records)
      cursor  (assoc-in [:cursors stage-id] (cursor-entry stage-def (:schema-name result) cursor)))))

(comment
  (inputs (begin []) {} {:stage/dependencies []}))
