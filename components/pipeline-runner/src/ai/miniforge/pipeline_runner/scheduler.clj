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
            [ai.miniforge.pipeline-runner.recovery :refer [rejections-not-lifted]]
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
  "Collect input datasets and flattened records produced by upstream stages,
   and the records that rules of upstream stages rejected."
  [stage-def stage-map stage-outputs stage-runs]
  (let [dep->dataset (fn [dep-id]
                       (when-let [recs (get stage-outputs dep-id)]
                         [(get-in stage-map [dep-id :stage/name]) recs]))
        datasets    (into {} (keep dep->dataset) (:stage/dependencies stage-def))]
    {:datasets           datasets
     :records            (vec (mapcat val datasets))
     :quality/rejections (rejected-upstream stage-map stage-runs (:stage/id stage-def))}))

(defn- ^{:stratum 0} naming-publishers
  "`context` with the names of the publish stages in `stage-map`, when
   records have ids: a spawned publish stage needs a name of its own then."
  [context stage-map]
  (let [publishers (filter (comp #{:publish} :stage/family) (vals stage-map))]
    (cond-> context
      (:pipeline/record-id context) (assoc :pipeline/publish-names (into #{} (map :stage/name) publishers)))))

;------------------------------------------------------------------------------ Layer 1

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
   The children a stage's result lists under :stage/spawns are injected into
   the run-atom and stage-map before the parent is marked complete."
  [run-atom stage-map connectors context stage-outputs stage-runs cursors]
  (let [stage-id  (first (dag/ready-tasks @run-atom))
        stage-def (get stage-map stage-id)
        _         (dag/transition-task! run-atom stage-id :ready nil)
        _         (dag/transition-task! run-atom stage-id :running nil)
        inputs    (-> (collect-inputs stage-def stage-map stage-outputs stage-runs)
                      (update :quality/rejections into (rejections-not-lifted context stage-def stage-outputs)))
        result    (execute-stage stage-def connectors (naming-publishers context stage-map) inputs)

        ;; Inject the children the stage decided on before marking parent
        ;; terminal so they depend on parent-id and become ready once parent
        ;; completes.
        children       (:stage/spawns result)
        new-stage-map  (if (seq children)
                         (inject-spawned-stages! run-atom stage-map children stage-id)
                         stage-map)
        _              (apply-stage-result! run-atom stage-id result)]
    [(if (:records result) (assoc stage-outputs stage-id (:records result)) stage-outputs)
     (conj stage-runs (dissoc result :records :cursor))
     (if (:cursor result)
       (assoc cursors stage-id (cursor-entry stage-def (:schema-name result) (:cursor result)))
       cursors)
     new-stage-map]))

(comment
  (collect-inputs {:stage/dependencies []} {} {} []))
