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
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.resource-cleanup.interface :as cleanup])
  (:import [java.time Instant Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} now [] (str (Instant/now)))

(defn ^{:stratum 0} failed-check? [pr]
  (some #(contains? #{"FAILURE" "CANCELLED" "TIMED_OUT" "ACTION_REQUIRED"} (:conclusion %))
        (:statusCheckRollup pr)))

(defn ^{:stratum 0} elapsed? [timestamp hours]
  (>= (.toHours (Duration/between (Instant/parse timestamp) (Instant/now))) hours))

(defn ^{:stratum 0} save! [root config ledger record]
  (state/persist! root config ledger)
  record)

(defn ^{:stratum 0} previous-run-completed? [source config record]
  (when-let [id (last (re-find #"/actions/runs/([0-9]+)$" (:run_url record)))]
    (= "completed" (state/execute! source "gh" "api"
                                   (str "repos/" (:target-repo config) "/actions/runs/" id) "--jq" ".status"))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} expired? [config record]
  (elapsed? (:started_at record) (:max-pr-age-hours config)))

(defn ^{:stratum 1} execution-failed! [config source record error]
  (when-let [fatal (cleanup/fatal-cause error)] (cleanup/propagate! fatal))
  (binding [*out* *err*] (println (redaction/redact (ex-message error))))
  (try
    (if-let [pr (github/find-pr source config (:branch record))]
      (assoc record :status "running" :reason "publication_pending_reconciliation"
             :pr_number (:number pr) :pr_url (:url pr) :updated_at (now))
      (assoc record :status "failed" :reason "execution_exception" :updated_at (now)))
    (catch Exception lookup-error
      (when-let [fatal (cleanup/fatal-cause lookup-error)] (cleanup/propagate! fatal))
      (assoc record :status "running" :reason "publication_pending_reconciliation" :updated_at (now)))))

(defn ^{:stratum 1} terminal! [root source config ledger record pr reason]
  (when (and (attempt/owned-pr? record pr) (= "OPEN" (:state pr)))
    (state/execute! source "gh" "pr" "close" (str (:pr_number record)) "--repo" (:target-repo config)))
  (let [finished (assoc record :status "tabled" :reason reason :updated_at (now))]
    (save! root config (attempt/record-attempt ledger finished) finished)))

(defn ^{:stratum 1} request-review! [root source config ledger record]
  (let [pending (-> record (update :review_requests (fnil inc 0)) (assoc :review_requested_at (now)))]
    (save! root config (attempt/record-attempt ledger pending) pending)
    (github/request-review! source config pending)
    pending))

(defn ^{:stratum 1} review-due? [config record pr]
  (and (not (github/current-copilot-review? pr))
       (< (get record :review_requests 0) (:max-review-requests config))
       (or (nil? (:review_requested_at record))
           (elapsed? (:review_requested_at record) (:review-retry-hours config)))))

(defn ^{:stratum 1} merge-and-observe! [root source config ledger record]
  (let [validated (assoc record :adoption_head (:head_commit record) :adoption_checked_at (now))]
    (save! root config (attempt/record-attempt ledger validated) validated)
    (github/merge! source config validated)
    (let [pr (github/read-pr source config validated)
          observed (attempt/reconcile validated pr (now))]
      (save! root config (attempt/record-attempt ledger observed) observed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [config source candidate record]
  (try
    (let [path (str (fs/create-temp-file {:prefix "catalog-spec-" :suffix ".edn"}))
        _ (spit path (pr-str (factory/specification config candidate record)))
        context (factory/execute! config candidate record source path)
        publication (factory/publish! config record context source)]
      (factory/outcome record context publication (now)))
    (catch Exception error (execution-failed! config source record error))))

(defn ^{:stratum 2} recover! [root source config ledger record pr]
  (if (or (expired? config record) (previous-run-completed? source config record))
    (let [recovered (cond-> record pr (assoc :pr_number (:number pr) :pr_url (:url pr))) ]
      (terminal! root source config ledger recovered pr "interrupted_without_review_receipt"))
    (assoc record :observation "previous_run_pending")))

(defn ^{:stratum 2} advance! [root source ledger config record pr]
  (let [threads (when (attempt/owned-pr? record pr) (github/threads source config (:pr_number record))) ]
    (cond
      (not (attempt/matching-pr? record pr)) (terminal! root source config ledger record pr "head_or_ownership_changed")
      (failed-check? pr) (terminal! root source config ledger record pr "ci_failed")
      (and threads (not (github/no-open-threads? threads))) (terminal! root source config ledger record pr "external_review_findings")
      (and (github/current-copilot-review? pr) (not (github/current-copilot-approval? config pr)))
      (terminal! root source config ledger record pr "external_review_not_approved")
      (expired? config record) (terminal! root source config ledger record pr "validation_timed_out")
      (review-due? config record pr) (request-review! root source config ledger record)
      (github/merge-ready? config record pr threads) (merge-and-observe! root source config ledger record)
      :else (assoc record :observation "awaiting_validation"))))
