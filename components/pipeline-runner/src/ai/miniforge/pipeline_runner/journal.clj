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
(ns ai.miniforge.pipeline-runner.journal
  "What a run writes down so that another process can go on with it after
   its own died: that a stage starts, before it does, and how it ended,
   before anything goes on from that. It writes to an owned run of
   `pipeline-run-store`. A run given none keeps no journal."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-run-store.interface :as run-store]
            [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.pipeline-runner.publication :as publication]
            [ai.miniforge.pipeline-runner.record-identity :refer [record-ids]]
            [ai.miniforge.pipeline-runner.stage-exec :refer [with-outcome]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private always-storable
  "The parts of a stage result that hold no value of a record or a cursor,
   but for the record ids."
  [:stage/id :stage/name :status :retry-count :started-at :completed-at
   :error-message :error-type :error-kind :anomaly/category
   :publish/deliveries :quality/rejections :stage/read-ids])

(defn- ^{:stratum 0} replaces?
  "Whether a repeat of a publish stage with `config` replaces what its last
   attempt wrote. It does when the stage hands its sink, `connector`,
   another mode than the one that adds: the runner takes such a mode to
   write the sink's whole target, as `recovery/rewrites?` does. A sink whose
   every publish writes an output of its own is left out, whatever the mode:
   a repeat may leave two outputs."
  [connector config]
  (and (not= publication/adding-mode (publication/sink-mode config))
       (not (conn/whole-output? connector))))

(defn- ^{:stratum 0} end!
  [owned attempt result]
  (let [outcome (get-in result [:stage/outcome :stage.outcome/kind])
        end     {:result   result
                 :outcome  outcome
                 :children (:stage/spawns result)
                 :at       (Instant/now)}]
    (run-store/end-attempt! owned attempt end)))

(defn- ^{:stratum 0} recorded
  [result ended]
  (cond-> {:result result}
    (anomaly/anomaly? ended) (assoc :anomaly ended)))

(defn ^{:stratum 0} run-identity
  "The id and creation time that the run has in every process that goes on
   with it, or nil for a run without a journal."
  [owned]
  (when owned
    (let [{:run/keys [execution-id created-at]} (run-store/current-state owned)]
      {:pipeline-run/id         execution-id
       :pipeline-run/created-at created-at})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repeatable?
  "Whether `stage` may run again when nobody knows how its last attempt
   ended. Only a publish stage changes anything outside the run. It may when
   its config says that a repeat does no harm, or when a repeat replaces
   what the attempt wrote; see `replaces?`."
  [connectors {:stage/keys [family connector-ref config]}]
  (or (not= :publish family)
      (true? (:publish/repeatable? config))
      (replaces? (get connectors connector-ref) config)))

(defn- ^{:stratum 1} not-storable
  "What is left of `result` when the store cannot hold it. A stage that had
   completed fails, since a later process could not go on from its records.
   Their ids stay, under :stage/read-ids, when the pipeline declares a
   `record-id`: the run still says what became of each record."
  [record-id {:keys [status records] :as result}]
  (let [kept    (select-keys result always-storable)
        message (msg/t :run/result-not-storable {:name (:stage/name result)})
        failed  (assoc kept :status :failed :error-kind :not-storable :error-message message)
        named   (cond-> failed (and record-id records) (assoc :stage/read-ids (record-ids record-id records)))]
    (with-outcome (if (= :completed status) named kept))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Record that an attempt at `stage` starts. Returns what names the attempt,
   nil for a run without a journal, or an anomaly when that is not on disk;
   the stage must not start then."
  [owned connectors {:stage/keys [id] :as stage}]
  (when owned
    (let [again? (repeatable? connectors stage)
          start  {:repeatable? again?
                  :at          (Instant/now)}
          begin  #(run-store/start-attempt % id start)]
      (anomaly/let-ok [state (run-store/update-run! owned begin)]
        (run-store/running-attempt state id)))))

(defn ^{:stratum 2} record!
  "Record that `attempt` ended with `result`, in the journal of the run with
   `context`. Returns {:result r}, the result to go on with: `result`, or
   what is left of it when the store cannot hold it. With :anomaly the end
   is not on disk, and nothing may go on from it."
  [{:pipeline-run/keys [owned] :pipeline/keys [record-id]} attempt result]
  (let [ended (when owned (end! owned attempt result))
        kept  (when (= :invalid-input (:anomaly/type ended)) (not-storable record-id result))]
    (if kept
      (recorded kept (end! owned attempt kept))
      (recorded result ended))))

(comment
  (record! {} nil {:status :completed}))
