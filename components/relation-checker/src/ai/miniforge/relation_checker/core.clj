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
(ns ai.miniforge.relation-checker.core
  "Versioned authorization on trusted Sandbox objects. Jobs retains its own closed ports."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.relation-checker.decision :as decision]
   [ai.miniforge.relation-checker.graph :as graph]
   [ai.miniforge.relation-checker.schema :as schema]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/relation-checker/messages/system.edn" :relation-checker/messages))

(def ^{:private true :stratum 0} valid-query? (m/validator schema/Query))

(defn- ^{:stratum 0} bounded? [{:keys [work fan-out]} snapshot]
  (let [assignments (:assignments snapshot)
        controllers (:controllers snapshot)]
    (and (map? controllers) (map? assignments)
         (<= (+ (count controllers) (count assignments)) work)
         (every? #(and (set? %) (<= (count %) fan-out)) (vals assignments))
         (<= (reduce + (count controllers) (map (comp inc count) (vals assignments))) work))))

(defn ^{:stratum 0} visible [checker snapshot principal objects]
  (if (and (fn? checker) (vector? objects))
    (filterv (fn [object]
               (let [action (if (= :sandbox/project (:kind object)) :sandbox/discover :sandbox/read)]
                 (= :allow (checker snapshot principal action object))))
             objects)
    []))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal [diagnostic]
  (anomaly/anomaly :invalid-input (translate :invalid-policy) diagnostic))

(defn ^{:stratum 1} page [checker snapshot principal objects limit continuation]
  (when (pos-int? limit)
    (let [scope [(:tenant snapshot) (:revision snapshot) (:mapping-revision snapshot)
                 (:principal/kind principal) (:principal/id principal)]
          rows (visible checker snapshot principal objects)
          position (juxt :kind :id)
          offset (if (nil? continuation) 0
                     (when (= scope (:scope continuation))
                       (inc (.indexOf (mapv position rows) (:after continuation)))))]
      (when (or (nil? continuation) (and (pos-int? offset) (< offset (count rows))))
        (let [items (vec (take limit (drop offset rows)))]
          (cond-> {:objects items :total (count rows)}
            (< (+ offset (count items)) (count rows))
            (assoc :next {:scope scope :after (position (peek items))})))))))

(defn- ^{:stratum 1} evaluator [policy resolved]
  (fn [snapshot principal action object]
    (if (and (map? snapshot) (bounded? (:limits policy) snapshot)
             (valid-query? [snapshot principal action object]))
      (decision/decide policy resolved snapshot principal action object)
      :indeterminate)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} activate [policy]
  (let [result (graph/resolve-sets policy)]
    (if-let [resolved (:resolved result)]
      (evaluator policy resolved)
      (refusal result))))
