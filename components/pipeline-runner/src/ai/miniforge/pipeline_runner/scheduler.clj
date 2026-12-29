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
(ns ai.miniforge.pipeline-runner.scheduler
  "One scheduling step: run the next ready stage with its collected inputs,
   wire in the children its result says it spawned, and record the result
   in the run atom."
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.pipeline-runner.connector-stage :refer [cursor-entry]]
            [ai.miniforge.pipeline-runner.publication :refer [rejected-upstream]]
            [ai.miniforge.pipeline-runner.recovery :refer [due-records rejections-not-lifted]]
            [ai.miniforge.pipeline-runner.spawn :refer [inject-spawned-stages!]]
            [ai.miniforge.pipeline-runner.stage-exec :refer [execute-stage]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} skip-remaining-tasks!
  "Skip all still-pending tasks. Called when any stage fails to halt execution."
  [run-atom]
  (doseq [[task-id task] (:run/tasks @run-atom)
          :when (= :pending (:task/status task))]
    (dag/transition-task! run-atom task-id :skipped nil)))

(defn- ^{:stratum 0} collect-inputs
  "What the stages upstream of `stage-def` produced: the :records, in the
   order the stage lists those stages, and the same records by stage name
   under :datasets; and the records that their rules rejected. Stages
   spawned by different parents may share a name, and then share a dataset."
  [stage-def stage-map stage-outputs stage-runs]
  (let [produced (for [dep-id (distinct (:stage/dependencies stage-def))
                       :let   [records (get stage-outputs dep-id)]
                       :when  records]
                   [(get-in stage-map [dep-id :stage/name]) records])]
    {:datasets           (reduce (fn [datasets [stage-name records]]
                                   (update datasets stage-name (fnil into []) records))
                                 {}
                                 produced)
     :records            (into [] (mapcat second) produced)
     :quality/rejections (rejected-upstream stage-map stage-runs (:stage/id stage-def))}))

(defn- ^{:stratum 0} without-held
  "`inputs` without the records that `held` names, the rejections of an
   earlier run that still hold: the stage that made them would have kept
   them from the stage that reads these."
  [inputs record-id held]
  (let [open (partial due-records record-id (complement (into #{} (map :record/id) held)))]
    (-> inputs (update :records open) (update :datasets update-vals open))))

(defn- ^{:stratum 0} names-by-family
  "The names of the publish stages and of the validate stages in
   `stage-map`, {family #{name}}."
  [stage-map]
  (-> (group-by :stage/family (vals stage-map))
      (select-keys [:publish :validate])
      (update-vals #(into #{} (map :stage/name) %))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} naming-stages
  "`context` with those names, when records have ids: a spawned stage of
   either family needs a name of its own then."
  [context stage-map]
  (cond-> context
    (:pipeline/record-id context) (assoc :pipeline/stage-names (names-by-family stage-map))))

(defn- ^{:stratum 1} inputs-of
  "What `stage-def` reads: what the stages before it produced and rejected,
   and the rejections of the run this one goes on from that still hold,
   without the records those name."
  [context stage-map stage-def stage-outputs stage-runs]
  (let [held (rejections-not-lifted context stage-map stage-def stage-outputs stage-runs)]
    (cond-> (update (collect-inputs stage-def stage-map stage-outputs stage-runs) :quality/rejections into held)
      (seq held) (without-held (:pipeline/record-id context) held))))

(defn- ^{:stratum 1} apply-stage-result!
  "Update run-atom based on stage result. A stage that did not complete
   (failed or cancelled) fails its task and skips the remaining tasks."
  [run-atom stage-id result]
  (if (= :completed (:status result))
    (dag/mark-completed! run-atom stage-id nil)
    (do
      (dag/mark-failed! run-atom stage-id {:reason (:error-message result)} nil)
      (skip-remaining-tasks! run-atom))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} step-pipeline
  "Execute the next ready stage. Returns [stage-outputs stage-runs cursors stage-map].
   Its stage run lists the stages it waited for under :stage/dependencies,
   children spawned during the run included.
   The children a stage's result lists under :stage/spawns are injected into
   the run-atom and stage-map before the parent is marked complete."
  [run-atom stage-map connectors context stage-outputs stage-runs cursors]
  (let [stage-id  (first (dag/ready-tasks @run-atom))
        stage-def (get stage-map stage-id)
        _         (dag/transition-task! run-atom stage-id :ready nil)
        _         (dag/transition-task! run-atom stage-id :running nil)
        inputs    (inputs-of context stage-map stage-def stage-outputs stage-runs)
        result    (execute-stage stage-def connectors (naming-stages context stage-map) inputs)
        waited-on (vec (:stage/dependencies stage-def))

        ;; Inject the children the stage decided on before marking parent
        ;; terminal so they depend on parent-id and become ready once parent
        ;; completes.
        children       (:stage/spawns result)
        new-stage-map  (if (seq children)
                         (inject-spawned-stages! run-atom stage-map children stage-id)
                         stage-map)
        _              (apply-stage-result! run-atom stage-id result)]
    [(if (:records result) (assoc stage-outputs stage-id (:records result)) stage-outputs)
     (conj stage-runs (-> (dissoc result :records :cursor)
                          (assoc :stage/dependencies waited-on)))
     (if (:cursor result)
       (assoc cursors stage-id (cursor-entry stage-def (:schema-name result) (:cursor result)))
       cursors)
     new-stage-map]))

(comment
  (collect-inputs {:stage/dependencies []} {} {} []))
