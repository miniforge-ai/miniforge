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
(ns ai.miniforge.cli.catalog.attempt
  "Implementation attempt identities, history, and observed adoption.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} active-statuses
  "Attempts that own the single implementation lane."
  #{"running" "pr_open"})

(defn ^{:stratum 0} adopted? [ledger card]
  (some #(and (= (:key card) (:card_key %)) (= "adopted" (:status %))) (:attempts ledger)))

(defn ^{:stratum 0} record-attempt [ledger record]
  (let [others (remove #(= (:id record) (:id %)) (:attempts ledger))]
    {:schema_version 1 :attempts (conj (vec others) record)}))

(defn ^{:stratum 0} owned-pr? [record pr]
  (and (= (:pr_number record) (:number pr))
       (= (:target_repo record) (get-in pr [:repository :nameWithOwner]))
       (= (:target_repo record) (get-in pr [:headRepository :nameWithOwner]))
       (= (:branch record) (:headRefName pr))
       (= (:base_branch record) (:baseRefName pr))))

(defn ^{:stratum 0} attempted? [ledger card]
  (some #(and (= (:key card) (:card_key %))
              (= (:commit card) (:source_commit %))) (:attempts ledger)))

(defn ^{:stratum 0} attempt [candidate context now]
  (let [{:keys [card assessment]} candidate
        id (:id context)
        provenance (select-keys context [:target_repo :base_branch :baseline_commit :branch :run_url])]
    (merge provenance
           {:id id
            :card_key (:key card)
            :title (:title card)
            :source_repo (:repo card)
            :source_commit (:commit card)
            :assessment_commit (:target_commit assessment)
            :status "running"
            :started_at now
            :updated_at now})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matching-pr? [record pr]
  (and (owned-pr? record pr) (= (:head_commit record) (:headRefOid pr))))

(defn ^{:stratum 1} active-attempt [ledger]
  (first (filter #(contains? active-statuses (:status %)) (:attempts ledger))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reconcile [record pr now]
  (cond
    (and (matching-pr? record pr) (= "MERGED" (:state pr)) (seq (get-in pr [:mergeCommit :oid]))
         (= (:head_commit record) (:adoption_head record))
         (true? (:experiment_passed record)) (true? (:factory_review_passed record)))
    (assoc record :status "adopted" :merge_commit (get-in pr [:mergeCommit :oid]) :updated_at now)

    (and (owned-pr? record pr) (contains? #{"CLOSED" "MERGED"} (:state pr)))
    (assoc record :status "tabled" :updated_at now :merge_commit (get-in pr [:mergeCommit :oid])
           :reason (if (= "MERGED" (:state pr)) "merged_without_adoption_receipt" "closed"))

    :else record))
