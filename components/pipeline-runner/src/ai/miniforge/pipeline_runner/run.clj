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
(ns ai.miniforge.pipeline-runner.run
  "Pipeline execution: build the run and its DAG, then loop scheduling steps
   until every stage is terminal."
  (:require [ai.miniforge.pipeline.interface :as pipeline]
            [ai.miniforge.pipeline-runner.core :as core]
            [ai.miniforge.pipeline-runner.journal :as journal]
            [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.pipeline-runner.preflight :as preflight]
            [ai.miniforge.pipeline-runner.progress :as progress]
            [ai.miniforge.pipeline-runner.publication :as publication]
            [ai.miniforge.pipeline-runner.record-identity :refer [record-ids]]
            [ai.miniforge.pipeline-runner.record-outcomes :refer [record-outcomes]]
            [ai.miniforge.pipeline-runner.recovery :as recovery]
            [ai.miniforge.pipeline-runner.replay :refer [replay!]]
            [ai.miniforge.pipeline-runner.scheduler :refer [step!]]
            [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.schema.interface :as schema]
            [clojure.string :as str])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stage->task-def
  "Convert a pipeline stage to a DAG task definition."
  [{:stage/keys [id dependencies]}]
  {:task/id id :task/deps (set dependencies)})

(defn- ^{:stratum 0} outcomes-by-record
  "{:pipeline-run/record-outcomes [...]} for a run of a pipeline that
   declares `record-id`. Without a declaration a record has no name that
   holds from one stage to the next, so there is nothing to report. A stage
   whose spawning failed has no output, and its run names what it read. A
   run that goes on from `earlier` also says so, under
   :pipeline-run/recovers."
  [record-id earlier connectors {:keys [stages stage-outputs stage-runs] :as dag-result}]
  (when record-id
    (let [ids      (into (update-vals stage-outputs (partial record-ids record-id))
                         (map (juxt :stage/id :stage/read-ids))
                         (filter :stage/read-ids stage-runs))
          outcomes (record-outcomes stages ids stage-runs)
          before   (:pipeline-run/record-outcomes earlier)
          merged   (if earlier (recovery/outcomes-after before connectors dag-result ids outcomes) outcomes)]
      (cond-> {:pipeline-run/record-outcomes merged}
        earlier (assoc :pipeline-run/recovers (:pipeline-run/id earlier))))))

(defn- ^{:stratum 0} failure
  "Why the run failed, or nil. A journal that could not keep up, `halted`,
   comes first, then the stage that stopped the run, `stopped`. A run that
   no stage stopped still fails when it ends with a delivery of the run it
   recovers open at a publish stage or, under :require-complete, a record no
   stage of that run finished with, or one that a rejection kept from a
   publish stage of that run that `stages` lack."
  [policy outcomes stopped {:keys [stages failed? halted]}]
  (let [stage       {:name (:stage/name stopped)}
        left-open   (seq (into (publication/left-open policy outcomes) (recovery/kept-from policy stages outcomes)))
        unprocessed (publication/unprocessed policy outcomes)]
    (cond
      halted                           (msg/t :run/halted {:reason (name (:anomaly/type halted))})
      (= :cancelled (:status stopped)) (msg/t :run/stage-cancelled stage)
      failed?                          (msg/t :run/stage-failed stage)
      left-open                        (msg/t :run/deliveries-left-open {:stages (str/join ", " left-open)})
      unprocessed                      (msg/t :run/records-left-unprocessed {:count unprocessed}))))

(defn- ^{:stratum 0} run-pipeline-dag
  "Run the stages of `run-atom` until every task is terminal, or until the
   run's journal cannot keep up, and return what the run leaves; see
   `progress/finish` and `progress/halt`.

   A run that is not terminal and has no task ready would loop forever, as
   when a failed transition left the run atom unchanged. It ends as a failed
   run instead, with its pending tasks skipped."
  [run-atom progress connectors context]
  (loop [progress progress]
    (cond
      (:halted progress)                   (progress/halt progress)
      (dag/all-terminal? @run-atom)        (progress/finish run-atom progress)
      (empty? (dag/ready-tasks @run-atom)) (progress/give-up! run-atom progress)
      :else                                (recur (step! run-atom progress connectors context)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-preflighted-pipeline
  "Execute a pipeline that passed validation and preflight, from where the
   journal its context holds left off; see `replay`. A run whose journal
   could not keep up ends :failed, and says why under :journal/anomaly.
   Otherwise a run whose stage was cancelled ends :cancelled; a run with
   any other unfinished stage ends :failed, as does one that ends with a
   delivery of the run it recovers open at a publish stage, or, under
   :require-complete, with a record no stage of that run finished with; a
   run that left records out, as its publication policy allows, ends
   :partial."
  [pipeline-def connectors context]
  (let [{:pipeline/keys [id version stages mode]} pipeline-def
        run-mode     (or mode :full-refresh)
        declared     {:pipeline-run/pipeline-id id
                      :pipeline-run/version     version
                      :pipeline-run/mode        run-mode}
        kept         (journal/run-identity (:pipeline-run/owned context))
        run-result   (core/create-pipeline-run (merge declared kept))
        pipeline-run (:pipeline-run run-result)
        task-defs    (map stage->task-def stages)
        run-atom     (dag/create-run-atom
                      (dag/create-dag-from-tasks (random-uuid) task-defs))
        record-id    (:pipeline/record-id pipeline-def)
        policy       (publication/policy pipeline-def)
        dag-context  (assoc context :pipeline/record-id record-id :pipeline/publication policy)
        replayed     (replay! run-atom (progress/begin stages) connectors dag-context)
        {:keys [stage-runs cursors halted] :as dag-result}
        (run-pipeline-dag run-atom replayed connectors dag-context)
        outcomes     (outcomes-by-record record-id (:pipeline-run/recovers context) connectors dag-result)
        records      (:pipeline-run/record-outcomes outcomes)
        stopped      (first (remove #(= :completed (:status %)) stage-runs))
        cancelled?   (and (nil? halted) (= :cancelled (:status stopped)))
        error        (failure policy records stopped dag-result)
        status       (cond
                       cancelled? :cancelled
                       error      :failed
                       :else      (publication/run-status policy records))
        final-run    (merge pipeline-run
                            {:pipeline-run/status            status
                             :pipeline-run/stage-runs        stage-runs
                             :pipeline-run/connector-cursors cursors
                             :pipeline-run/started-at        (:pipeline-run/created-at pipeline-run)
                             :pipeline-run/completed-at      (Instant/now)}
                            outcomes)
        details      (cond-> {:pipeline-run final-run}
                       halted (assoc :journal/anomaly halted))]
    (if error
      (schema/failure :pipeline-run error details)
      (schema/success :pipeline-run final-run))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-pipeline
  "Execute a pipeline using dag-executor for dependency scheduling.
   Runs stages in topological order. Each stage result feeds into dependent stages.
   Stops on first failure — skips all remaining pending stages.

   Before any stage runs, preflight checks that every connector, transform,
   quality rule and spawn function the pipeline names resolves. A preflight
   failure returns the schema/failure from `preflight/check`, carrying
   :preflight/problems; no connector is opened.

   A pipeline may declare how its records are named, under
   :pipeline/record-id: a field, or a vector of fields, whose values differ
   from record to record. Its run then lists what became of each record under
   :pipeline-run/record-outcomes; see `record-outcomes/record-outcomes`.
   Under :pipeline/publication it says whether a run may leave records out;
   see `publication`.

   A run goes on from an earlier one of the same pipeline when the context
   has that run, with its id, pipeline id, version and record outcomes,
   under :pipeline-run/recovers; see `recovery`. One that cannot is refused
   before preflight.

   A run keeps a journal when the context has an owned run of
   `pipeline-run-store` under :pipeline-run/owned, one of the pipeline's own
   plan. It records there that each stage starts, before it does, and how it
   ended, before anything goes on from that; see `journal`. The run then has
   the id and creation time of that owned run. When the owned run has ended
   stages, from a process that died, the run goes on after them and runs
   none of them again; see `replay`. A publish stage that was running then,
   and may not repeat, fails with each delivery :unknown. A run whose
   journal cannot be read or written stops, and is a failure that says why
   under :journal/anomaly.

   context may include:
     :transforms  — map of keyword → (fn [records config] -> records)
     :spawn-fns   — map of keyword → (fn [records config] -> [spawn-request ...])"
  [pipeline-def connectors context]
  (let [validation (pipeline/validate-pipeline pipeline-def)
        valid?     (schema/succeeded? validation)
        earlier    (:pipeline-run/recovers context)
        refused    (when (and valid? earlier) (recovery/problem pipeline-def earlier))
        checked    (when (and valid? (nil? refused)) (preflight/check pipeline-def connectors context))]
    (cond
      (not valid?)             (schema/failure-with-errors :pipeline-run (:errors validation))
      refused                  (schema/failure :pipeline-run refused)
      (schema/failed? checked) checked
      :else                    (run-preflighted-pipeline pipeline-def connectors context))))

(comment
  (stage->task-def {:stage/id (random-uuid) :stage/dependencies []}))
