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
(ns ai.miniforge.cli.catalog.runtime
  "Factory and GitHub effects for a single scheduled turn."
  (:require [babashka.fs :as fs]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.github :as github]
            [ai.miniforge.cli.catalog.state :as state]
  )
  (:import [java.time Instant Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} now [] (str (Instant/now)))

(defn ^{:stratum 0} failed-check? [pr]
  (some #(contains? #{"FAILURE" "CANCELLED" "TIMED_OUT" "ACTION_REQUIRED"} (:conclusion %))
        (:statusCheckRollup pr)))

(defn ^{:stratum 0} expired? [config record]
  (>= (.toHours (Duration/between (Instant/parse (:started_at record)) (Instant/now)))
      (:max-pr-age-hours config)))

(defn ^{:stratum 0} save! [root config ledger record]
  (state/persist! root config ledger)
  record)

(defn ^{:stratum 0} previous-run-completed? [source config record]
  (when-let [id (last (re-find #"/actions/runs/([0-9]+)$" (:run_url record)))]
    (= "completed" (state/execute! source "gh" "api"
                                   (str "repos/" (:target-repo config) "/actions/runs/" id) "--jq" ".status"))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute! [config source candidate record]
  (let [path (str (fs/create-temp-file {:prefix "catalog-spec-" :suffix ".edn"}))
        _ (spit path (pr-str (factory/specification config candidate record)))
        context (factory/execute! config candidate record source path)
        publication (factory/publish! config record context source)]
    (factory/outcome record context publication (now))))

(defn ^{:stratum 1} terminal! [root source config ledger record pr reason]
  (when (and (attempt/owned-pr? record pr) (= "OPEN" (:state pr)))
    (state/execute! source "gh" "pr" "close" (str (:pr_number record)) "--repo" (:target-repo config)))
  (let [finished (assoc record :status "tabled" :reason reason :updated_at (now))]
    (save! root config (attempt/record-attempt ledger finished) finished)))

(defn ^{:stratum 1} merge-and-observe! [root source config ledger record]
  (github/merge! source config record)
  (let [pr (github/read-pr source config record)
        observed (attempt/reconcile record pr (now))]
    (save! root config (attempt/record-attempt ledger observed) observed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover! [root source config ledger record pr]
  (if (previous-run-completed? source config record)
    (let [recovered (cond-> record pr (assoc :pr_number (:number pr) :pr_url (:url pr))) ]
      (terminal! root source config ledger recovered pr "interrupted_without_review_receipt"))
    (assoc record :observation "previous_run_pending")))

(defn ^{:stratum 2} advance! [root source ledger config record pr]
  (let [threads (when (attempt/owned-pr? record pr) (github/threads source config (:pr_number record))) ]
    (cond
      (not (attempt/matching-pr? record pr)) (terminal! root source config ledger record pr "head_or_ownership_changed")
      (failed-check? pr) (terminal! root source config ledger record pr "ci_failed")
      (and threads (not (github/no-open-threads? threads))) (terminal! root source config ledger record pr "external_review_findings")
      (expired? config record) (terminal! root source config ledger record pr "validation_timed_out")
      (github/merge-ready? config record pr threads) (merge-and-observe! root source config ledger record)
      :else (assoc record :observation "awaiting_validation"))))
