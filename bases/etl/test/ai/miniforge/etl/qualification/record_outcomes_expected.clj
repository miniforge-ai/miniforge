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
(ns ai.miniforge.etl.qualification.record-outcomes-expected
  "What the runs of the record outcomes gate have to leave, worked out
   from the fixtures: how a run ends, which rule rejects, and how each
   record's delivery ends."
  (:require
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} failed-ending
  "How a run that failed ends: what whoever started it was told, with the
   exit status of a failure, and what its file says."
  [false :failed 1 :failed])

(def ^{:stratum 0} refused-ending
  "How a pipeline ends that is refused before it reads anything: whoever
   started it is told of a failure, and there is no run and no file."
  [false nil 1 nil])

(def ^{:stratum 0} unjudged-counts
  "The totals of a run whose validator gave no verdict: every record
   failed, unchecked, and none has a delivery."
  {:records/total         fx/record-count
   :records/by-processing {:failed fx/record-count}
   :records/by-verdict    {:unchecked fx/record-count}
   :records/by-delivery   {}})

(def ^{:stratum 0} partial-ending
  "How a run ends that published while it left records out. Its exit status
   is its own, neither that of a success nor that of a failure."
  [true :partial 3 :partial])

(def ^{:stratum 0} rejecting-rules
  "The rules a rejection by the Check stage names: the one that requires a
   :value, under the id the runner gives it."
  [:required-value])

(def ^{:stratum 0} ^:private delivered-by-recovery
  "The records the sink has confirmed once a recovery has sent the failed
   ones again."
  (into fx/delivered fx/failed))

(def ^{:stratum 0} ^:private delivered-of-all
  "The records the sink confirms when the rule accepts every record, the
   ones without a :value too."
  (into fx/delivered fx/rejected))

(def ^{:stratum 0} ^:private unconfirmed
  "The deliveries of a run whose sink's receipts are refused: none is
   confirmed."
  {:unknown fx/accepted nil fx/rejected})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} rejection
  "What the outcome of a rejected record says of the rules: the ones that
   rejected it, and the stage they did so at."
  {:rule/ids rejecting-rules :rule/stages {(:check fx/stage-names) rejecting-rules}})

(def ^{:stratum 1} ^:private sound-deliveries
  "The deliveries of each run whose sink's receipts are sound."
  {:partial                  {:delivered fx/delivered :failed fx/failed :unknown fx/unknown nil fx/rejected}
   :recovery                 {:delivered delivered-by-recovery :unknown fx/unknown nil fx/rejected}
   :repeatable-recovery      {:delivered fx/accepted nil fx/rejected}
   :complete-with-rejections {:not-attempted fx/accepted nil fx/rejected}
   :complete-with-failures   {:delivered delivered-of-all :failed fx/failed :unknown fx/unknown}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} deliveries
  "How each record's delivery has to end in each run that reaches its
   publish stage: {fixture-id {delivery record-ids}}. The ids under nil
   have no delivery, as a rule rejected them."
  (into sound-deliveries (map (juxt :fixture/id (constantly unconfirmed))) fx/broken-receipts))

(comment
  (update-vals (:partial deliveries) count))
