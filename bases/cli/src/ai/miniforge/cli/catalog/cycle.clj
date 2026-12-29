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
(ns ai.miniforge.cli.catalog.cycle
  "One bounded implementation turn, with effects supplied by the CLI adapter."
  (:require [clojure.string :as str]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.cli.catalog.plan :as plan]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} daily-budget-available? [config ledger now]
  (let [today (first (str/split now #"T"))
        started-today (filter #(str/starts-with? (:started_at %) today) (:attempts ledger))]
    (< (count started-today) (:max-new-attempts-per-day config))))

(defn ^{:stratum 0} start! [effects config snapshot candidate]
  (let [now ((:now effects))
        record ((:plan effects) config candidate now)
        ledger (attempt/record-attempt (:ledger snapshot) record)]
    ((:checkpoint effects) ledger record candidate)
    (let [outcome ((:execute effects) candidate record)
          finished (attempt/record-attempt ledger outcome)]
      ((:checkpoint effects) finished outcome nil)
      (when (= "pr_open" (:status outcome)) ((:published effects) outcome))
      outcome)))

(defn ^{:stratum 0} observe! [effects config ledger record]
  (let [pr ((:find-pr effects) record)
        now ((:now effects))
        observed (attempt/reconcile record pr now)]
    (cond
      (not= (:status record) (:status observed))
      ((:save effects) (attempt/record-attempt ledger observed) observed)

      (= "running" (:status record))
      ((:recover effects) ledger record pr)

      :else ((:advance-pr effects) ledger config record pr))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} turn! [effects config snapshot]
  (let [ledger (:ledger snapshot)
        active (attempt/active-attempt ledger)
        candidate (plan/next-candidate (:policy config) (:catalog snapshot) (:packet snapshot)
                                       (:decisions snapshot) ledger)]
    (cond
      active (observe! effects config ledger active)
      (not (daily-budget-available? config ledger ((:now effects)))) {:status "daily_budget"}
      candidate (start! effects config snapshot candidate)
      :else {:status "no_candidate"})))
