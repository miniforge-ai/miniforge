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
(ns ai.miniforge.relation-checker.interface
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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} evaluator [policy resolved]
  (fn [snapshot principal action object]
    (if (and (map? snapshot) (bounded? (:limits policy) snapshot)
             (valid-query? [snapshot principal action object]))
      (decision/decide policy resolved snapshot principal action object)
      :indeterminate)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} activate
  "Compile a trusted policy revision or return an invalid-input anomaly.
   The returned function takes a current tenant snapshot, authenticated principal,
   action and stored object. Only :allow permits a relationship check to pass.
   :deny and :indeterminate both withhold access. The identity adapter must supply
   complete verified memberships and current controller bindings at each use."
  [policy]
  (if-let [resolved (and (m/validate schema/Policy policy) (graph/resolve-sets policy))]
    (evaluator policy resolved)
    (anomaly/anomaly :invalid-input (translate :invalid-policy) {})))
