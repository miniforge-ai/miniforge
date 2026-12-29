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
(ns ai.miniforge.cli.catalog.retry
  "Manual retry with immutable inputs or a fresh plan after an unpublished failure."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.cli.catalog.cycle :as cycle]
            [ai.miniforge.cli.catalog.plan :as plan]
            [ai.miniforge.cli.catalog.runtime :as runtime]
            [ai.miniforge.cli.catalog.state :as state]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} immutable-fields
  "Identity and inputs that runtime recovery must never change."
  [:id :card_key :source_repo :source_commit :assessment_commit :baseline_commit
   :target_repo :base_branch :branch :started_at])

(defn ^{:stratum 0} restart [record run-url now]
  (let [previous (select-keys record [:run_url :status :reason :updated_at])]
    (-> record
        (dissoc :reason)
        (update :retry_history (fnil conj []) previous)
        (assoc :status "running" :run_url run-url :updated_at now))))

(defn ^{:stratum 0} request-run-id [config record]
  (let [prefix (java.util.regex.Pattern/quote (str "https://github.com/" (:target-repo config) "/actions/runs/"))
        pattern (re-pattern (str "^" prefix "([0-9]+)$"))]
    (state/checked [:re pattern] (:run_url record))
    (second (re-matches pattern (:run_url record)))))

(defn ^{:stratum 0} fresh-candidate
  "Relax duplicate suppression only for the named failure. Keep the real ledger intact."
  [policy {:keys [catalog packet decisions ledger]} record]
  (let [k (:card_key record)
        cards (filter #(= k (:key %)) (:cards catalog))
        rows (filter #(= k (:id %)) (:assessments packet))
        card (first cards)
        row (first rows)
        selection (update ledger :attempts #(remove #{record} %))]
    (when (and (seq k) (= 1 (count cards) (count rows)) (= k (:id card))
               (= (:source_repo record) (:repo card))
               (= (:source_commit record) (:commit card))
               (seq (:commit packet)) (= (:commit packet) (:target_commit row))
               (false? (:stale row)) (not= "table" (get-in decisions [(keyword k) :decision]))
               (contains? #{"gap" "new_capability" "problem_fix"} (:category row)))
      (plan/next-candidate policy {:cards [card]} packet {} selection))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} same-request? [record request]
  (and (= 1 (:schema_version request))
       (= (select-keys record immutable-fields) (select-keys (:record request) immutable-fields))
       (= (:card_key record) (get-in request [:candidate :card :key]))
       (= (:source_repo record) (get-in request [:candidate :card :repo]))
       (= (:source_commit record) (get-in request [:candidate :card :commit]))
       (= (:assessment_commit record) (get-in request [:candidate :assessment :target_commit]))))

(defn ^{:stratum 1} original-request! [source config record]
  (let [run-id (request-run-id config record)
        directory (fs/create-temp-dir {:prefix "catalog-retry-"})]
    (try+
      (state/execute! source "gh" "run" "download" run-id "--repo" (:target-repo config)
                      "--name" "catalog-request" "--dir" (str directory))
      (state/json-file (fs/path directory "request.json") nil)
      (finally (fs/delete-tree directory)))))

(defn ^{:stratum 1} fresh!
  "Start once with a fresh baseline after an expired, unpublished implementation failure."
  [effects config snapshot opts]
  (let [ledger (:ledger snapshot)
        matches (filter #(= (:fresh-after-id opts) (:id %)) (:attempts ledger))
        record (first matches)]
    (state/checked [:= true] (and (str/blank? (:retry-id opts)) (= 1 (count matches))
                                  (= "failed" (:status record)) (= "implementation_job_failed" (:reason record))
                                  (= (:target-repo config) (:target_repo record))
                                  (= (:source-branch config) (:base_branch record))
                                  (nil? (:pr_number record)) (nil? (:pr_url record)) (nil? (:head_commit record))
                                  (runtime/expired? config record)
                                  (cycle/daily-budget-available? config ledger ((:now effects)))))
    (let [candidate (state/checked [:map [:card :map] [:assessment :map]]
                                   (fresh-candidate (:policy config) snapshot record))]
      (request-run-id config record)
      (request-run-id config {:run_url (:run-url opts)})
      (state/checked [:= true] (true? (runtime/previous-run-completed? (:source opts) config record)))
      (state/checked :nil ((:find-pr effects) record))
      (cycle/start! effects config snapshot candidate))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retry! [effects config snapshot opts]
  (let [ledger (:ledger snapshot)
        record (first (filter #(= (:retry-id opts) (:id %)) (:attempts ledger)))]
    (state/checked [:= true] (and (= "failed" (:status record)) (nil? (attempt/active-attempt ledger))
                                  (= (:target-repo config) (:target_repo record))
                                  (nil? (:pr_number record)) (nil? (:head_commit record))))
    (state/checked [:= true] (not (runtime/expired? config record)))
    (state/checked [:= true] (true? (runtime/previous-run-completed? (:source opts) config record)))
    (request-run-id config {:run_url (:run-url opts)})
    (state/checked :nil ((:find-pr effects) record))
    (let [request (original-request! (:source opts) config record)
          _ (state/checked [:= true] (same-request? record request))
          resumed (restart record (:run-url opts) ((:now effects)))
          updated (attempt/record-attempt ledger resumed)]
      ((:checkpoint effects) updated resumed (:candidate request))
      ((:execute effects) (:candidate request) resumed))))
