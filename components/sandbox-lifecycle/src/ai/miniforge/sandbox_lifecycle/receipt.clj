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
(ns ai.miniforge.sandbox-lifecycle.receipt
  "Match the frozen inventory and protected evidence for one report."
  (:require
   [ai.miniforge.sandbox-lifecycle.report :as report]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} plain? [value]
  (and (map? value) (not (record? value)) (not (sorted? value))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} same-inventory? [inventory rows]
  (let [keys-for (juxt :scope :check)
        observed (map #(select-keys % [:scope :check :expected :source]) rows)]
    (and (vector? inventory) (= (count inventory) (count rows) (count (set (map keys-for rows))))
         (every? plain? inventory) (= (set inventory) (set observed)))))

(defn- ^{:stratum 1} same-run? [run expected]
  (and (plain? run) (plain? (:adapters run)) (= run expected)))

(defn- ^{:stratum 1} resolved? [matches? resolved rows]
  (let [linked (filter :evidence-ref rows)]
    (and (plain? resolved)
         (= (count linked) (count resolved) (count (set (map :evidence-ref linked))))
         (every? (fn [row]
                   (let [record (get resolved (:evidence-ref row))]
                     (and (plain? record) (= 2 (count record)) (plain? (:row record))
                          (= row (:row record)) (matches? (:run record)))))
                 linked))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} compare-report [limit data receipt]
  (when (and (plain? receipt) (= #{:sha256 :inventory :run :resolved} (set (keys receipt))))
    (when-let [doc (report/decode limit data (:sha256 receipt))]
      (let [run (dissoc doc :metadata :checks)
            rows (:checks doc)
            matches? #(same-run? % run)]
        (when (and (matches? (:run receipt))
                   (same-inventory? (:inventory receipt) rows)
                   (resolved? matches? (:resolved receipt) rows))
          (if (every? #(= :pass (:status %)) rows) :verified-rows :incomplete))))))

(comment (plain? {}))
