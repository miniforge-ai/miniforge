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
(ns ai.miniforge.sandbox-lifecycle.render
  "Assemble one report in the order fixed by the independent inventory."
  (:require
   [ai.miniforge.sandbox-lifecycle.receipt :as receipt]
   [ai.miniforge.sandbox-lifecycle.report :as report]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} gap? [row]
  (and (receipt/plain? row) (#{:fail :unrun} (:status row))
       (not (contains? row :evidence-ref))))

(defn- ^{:stratum 0} ordered-rows [{:keys [inventory resolved]} gaps]
  (let [id (juxt :scope :check)
        rows (into gaps (map :row) (vals resolved))
        index (into {} (map (juxt id identity)) rows)]
    (when (and (= (count index) (count rows)) (receipt/same-inventory? inventory rows))
      (mapv (comp index id) inventory))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} inputs? [{:keys [run inventory resolved] :as receipt} gaps]
  (and (= #{:run :inventory :resolved} (set (keys receipt)))
       (receipt/plain? run) (receipt/plain? (:adapters run))
       (not (contains? run :metadata)) (not (contains? run :checks))
       (vector? inventory) (every? receipt/plain? inventory)
       (receipt/plain? resolved) (every? receipt/plain? (vals resolved))
       (every? (comp receipt/plain? :row) (vals resolved))
       (vector? gaps) (every? gap? gaps)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} assemble [limit receipt gaps]
  (let [rows (and (receipt/plain? receipt) (inputs? receipt gaps) (ordered-rows receipt gaps))
        {:keys [data sha256] :as result} (and rows (report/encode limit (assoc (:run receipt) :checks rows)))]
    (when (and result (receipt/compare-report limit data (assoc receipt :sha256 sha256)))
      result)))

(comment (assemble 1 {} []))
