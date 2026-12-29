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
(ns ai.miniforge.policy-pack.external.results
  "Per-rule results and summary counts of an external PR evaluation, read
   from the `core/check-artifact` results of its changed files.

   Layer 0: no-counts, finding, entries, entry-rule-id, rule-outcome
   Layer 1: findings (over finding), summary (over no-counts),
            rule-result (over finding + rule-outcome)
   Layer 2: rule-results (over entries + entry-rule-id + rule-result)"
  (:require
   [ai.miniforge.policy-pack.compiler.check :as check]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} no-counts
  "Every summary count before anything is counted, so a severity or result
   with nothing in it still appears, as zero."
  {:critical 0 :high 0 :medium 0 :low 0 :info 0 :pass 0 :fail 0 :warn 0})

(defn- ^{:stratum 0} finding
  [{:keys [rule violation]}]
  (check/violation-with-rule rule violation))

(defn- ^{:stratum 0} entries
  [check-results ks]
  (for [result check-results
        k ks
        entry (get result k)]
    entry))

(defn- ^{:stratum 0} entry-rule-id
  "A refused rule's entry has `:code :policy-pack/invalid-glob` and names
   the rule in `:data`; every other entry's `:code` is its rule's id."
  [entry]
  (get-in entry [:data :rule/id] (:code entry)))

(defn- ^{:stratum 0} rule-outcome
  [failed warned rule-id]
  (cond (failed rule-id) :fail
        (warned rule-id) :warn
        :else :pass))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} findings
  "Every violation the checks in `check-results` found, each in
   `check/violation-with-rule`'s shape."
  [check-results]
  (mapv finding (mapcat :violations check-results)))

(defn ^{:stratum 1} summary
  "Counts of `findings` by `:severity` and of `per-rule` results by
   `:result`, each present even at zero, plus the `:total` findings."
  [findings per-rule]
  (let [severity-counts (frequencies (map :severity findings))
        result-counts (frequencies (map :result per-rule))
        total (count findings)]
    (merge no-counts severity-counts result-counts {:total total})))

(defn- ^{:stratum 1} rule-result
  [failed warned by-rule rule-id]
  (let [outcome (rule-outcome failed warned rule-id)
        violations (mapv finding (get by-rule rule-id))]
    {:rule/id rule-id
     :result outcome
     :violations violations}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rule-results
  "One result per rule that a check in `check-results` ran, and one for the
   rule a check refused, in the order the checks name them. A check that
   finds a glob that does not compile refuses the first rule holding one
   and runs no rule. A rule fails when a check refused it or counted its
   violation against the PR (`:blocking` or `:require-approval`), warns
   when a check kept it as a warning or audit, and passes otherwise."
  [check-results]
  (let [failing (map entry-rule-id (entries check-results [:blocking :require-approval]))
        failed (set failing)
        warned (set (map entry-rule-id (entries check-results [:warnings :audits])))
        by-rule (group-by (comp :rule/id :rule) (mapcat :violations check-results))
        rule-ids (distinct (concat (mapcat :rules-checked check-results) failing))]
    (mapv (partial rule-result failed warned by-rule) rule-ids)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (rule-results [{:rules-checked [:no-todo] :warnings [{:code :no-todo}]}])

  :leave-this-here)
