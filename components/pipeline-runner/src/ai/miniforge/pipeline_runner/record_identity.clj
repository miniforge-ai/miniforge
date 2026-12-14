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
(ns ai.miniforge.pipeline-runner.record-identity
  "How a run names its records. A pipeline declares the field, or the vector
   of fields, that identifies a record under :pipeline/record-id. Without a
   declaration a record is named by its position among the records a stage
   was given, which says nothing from one stage to the next."
  (:require
   [ai.miniforge.pipeline-runner.messages :as msg]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} declared-id
  "The record's values for `fields` as one string, or nil when it lacks one.
   A / inside a value that is joined with others is escaped, so a/b with c
   and a with b/c are two ids."
  [fields record]
  (let [values (map #(str (get record %)) fields)]
    (cond
      (some str/blank? values) nil
      (next values)            (str/join "/" (map #(str/escape % {\% "%25" \/ "%2F"}) values))
      :else                    (first values))))

(defn- ^{:stratum 0} repeated [ids]
  (into [] (keep (fn [[id n]] (when (< 1 n) id))) (frequencies (remove nil? ids))))

(defn- ^{:stratum 0} identity-failure
  "What a stage failed by a problem with its records' ids reports."
  [message-key params]
  {:error-message (msg/t message-key params)
   :error-kind    :record-identity})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record-ids
  "One id per record, in order: the value of the declared `record-id`
   field, its fields' values joined with / when it names several (a / or %
   inside one is written %2F or %25), or the record's position when nothing
   is declared. Nil for a record without a value in a declared field."
  [record-id records]
  (cond
    (nil? record-id)    (mapv str (range (count records)))
    (vector? record-id) (mapv (partial declared-id record-id) records)
    :else               (mapv (partial declared-id [record-id]) records)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} problem
  "The failure of stage `stage-name` when its `records` cannot each be named
   by the declared `record-id`, or nil. Some have no value in a declared
   field or, when `distinct?`, two share an id. A stage that answers for
   each record by id, as validate and publish stages do, could not say which
   of the two it means. With no `record-id` declared nothing is checked:
   positions are always there, and never shared."
  [record-id stage-name records distinct?]
  (when record-id
    (let [ids     (record-ids record-id records)
          missing (count (filter nil? ids))
          shared  (if distinct? (repeated ids) [])
          params  {:name stage-name :field record-id}]
      (cond
        (pos? missing) (identity-failure :run/record-id-missing (assoc params :count missing))
        (seq shared)   (assoc (identity-failure :run/record-id-repeated (assoc params :count (count shared)))
                              :record/repeated-ids shared)))))

(comment
  (record-ids [:series :date] [{:series "T10Y2Y" :date "2026-01-02"}]))
