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
(ns ai.miniforge.cli.catalog.plan
  "Pure catalog selection and experiment specification."
  (:require [clojure.string :as str]
            [ai.miniforge.cli.catalog.attempt :as attempt]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} explicit-adoption? [decisions card]
  (= "adopt" (get-in decisions [(keyword (:key card)) :decision])))

(defn- ^{:stratum 0} tabled? [decisions card]
  (= "table" (get-in decisions [(keyword (:key card)) :decision])))

(defn- ^{:stratum 0} current-assessment? [card row]
  (and (not (:stale row)) (= (:commit card) (:source_commit row))))

(defn- ^{:stratum 0} evidenced-experiment? [row]
  (and (not (str/blank? (:experiment row)))
       (some #(and (= "implementation" (:kind %)) (not (str/blank? (:path %)))) (:evidence row))))

(defn ^{:stratum 0} work-spec [config candidate record evidence]
  (let [template (:template config)
        {:keys [card assessment]} candidate
        ;; The preliminary branch description has no checkout yet. A worker
        ;; must use the validated attempt commit even after a local gate failure.
        baseline (when-let [sha (:baseline_commit record)]
                   (str/replace (:baseline-guidance template) "{baseline_commit}" sha))
        ;; Only the trusted template supplies retry instructions. Prior output stays data.
        guidance (when (seq (:retry_history record)) (:retry-guidance template))
        proposal (when (and guidance (:proposal candidate)) (:proposal-guidance template))
        description (str/join "\n\n" (remove nil? [(:description template) baseline guidance proposal evidence]))
        criteria (conj (:acceptance-criteria template) (:experiment assessment))]
    {:spec/title (:title card)
     :spec/description description
     :spec/workflow-type :canonical-sdlc
     :spec/intent {:type :feature :scope (:allowed-path-prefixes config)}
     :spec/repo-url (:repo-url template)
     :spec/branch (:source-branch template)
     :spec/llm-backend :opencode
     :spec/constraints (:constraints template)
     :spec/acceptance-criteria criteria
     :spec/metadata {:session-id (:id record) :catalog/card-key (:key card) :catalog/attempt record}
     :spec/priority (:priority template)
     :normative-refs (:normative-refs template)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} candidate-order [decisions {:keys [card assessment]}]
  [(not (explicit-adoption? decisions card)) (:priority assessment) (:key card)])

(defn- ^{:stratum 1} eligible? [policy decisions ledger active card row]
  (and row
       (evidenced-experiment? row)
       (not (tabled? decisions card))
       (not (attempt/attempted? ledger card))
       (not (attempt/adopted? ledger card))
       (contains? (:efforts policy) (:effort row))
       (contains? (:modes policy) (:mode row))
       (or (explicit-adoption? decisions card)
           (and (= "review" (:disposition row))
                (contains? active (:id card)) (current-assessment? card row)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} next-candidate [policy catalog packet decisions ledger]
  (when-not (attempt/active-attempt ledger)
    (let [rows (into {} (map (juxt :id identity) (:assessments packet)))
          active (set (:review_ids packet))]
      (->> (:cards catalog)
           (filter #(eligible? policy decisions ledger active % (get rows (:id %))))
           (map #(hash-map :card % :assessment (get rows (:id %))))
           (sort-by (partial candidate-order decisions))
           first))))
