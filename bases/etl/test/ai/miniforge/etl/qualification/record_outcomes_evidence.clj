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
(ns ai.miniforge.etl.qualification.record-outcomes-evidence
  "Reads what a run of the record outcomes gate left, as
   `record-outcomes-runs` returns it, for the criteria."
  (:require
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} outcomes
  "The outcome of each record, as the file `run` left has them."
  [run]
  (get-in run [:file :pipeline-run/record-outcomes]))

(defn ^{:stratum 0} counts
  "The totals in the file `run` left."
  [run]
  (get-in run [:file :pipeline-run/record-counts]))

(defn ^{:stratum 0} stage-run
  "The run of `stage`, a key of `fx/stage-names`, in `run`."
  [run stage]
  (some #(when (= (get fx/stage-names stage) (:stage/name %)) %) (:stage-runs run)))

(defn ^{:stratum 0} delivery
  "How the publish stage's delivery of the record ended, or nil when the
   stage was not given it."
  [{:record/keys [deliveries]}]
  (get deliveries (:publish fx/stage-names)))

(defn ^{:stratum 0} rules
  "What the outcome says of rules that rejected its record: the rules and
   their stages, or nothing."
  [outcome]
  (select-keys outcome [:rule/ids :rule/stages]))

(defn ^{:stratum 0} ending
  "How the run ended: what whoever started it was told, its exit status
   included, and what its file says."
  [{:keys [success? status exit-code file]}]
  [success? status exit-code (:pipeline-run/status file)])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stage-ending
  "How the run of `stage` in `run` ended: its status and, when it failed,
   the kind of its error."
  [run stage]
  ((juxt :status :error-kind) (stage-run run stage)))

(defn ^{:stratum 1} delivery-totals
  "The run's delivery totals for the publish stage, as its file has them."
  [run]
  (get-in (counts run) [:records/by-delivery (:publish fx/stage-names)]))

(defn ^{:stratum 1} ids-by
  "The record ids the run's file has under each value of `f`, sorted."
  [f run]
  (update-vals (group-by f (outcomes run)) (comp (partial into (sorted-set)) (partial map :record/id))))

(comment
  (ids-by :record/verdict {:file {:pipeline-run/record-outcomes [{:record/id "r-001" :record/verdict :accepted}]}}))
