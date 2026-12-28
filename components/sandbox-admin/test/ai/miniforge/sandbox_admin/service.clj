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
(ns ai.miniforge.sandbox-admin.service
  "An in-memory v1 Sandbox service for the portal's tests: synthetic data, no
   provider. Repeating an idempotency key under the same
   tenant, caller and action gets its first answer again."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-admin.rules :as rules]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-answer [state [kind id]]
  (case [kind (some? id)]
    ["capabilities" false] (rules/answer 200 (:capabilities state))
    ["definitions" false] (rules/answer 200 {:definitions (:definitions state [samples/definition])})
    ["environments" false] (rules/answer 200 {:environments (filterv #(rules/visible state (:environmentId %)) (vals (:environments state)))})
    ["environments" true] (if-let [env (rules/visible state id)] (rules/answer 200 env) (rules/answer 404 {}))
    ["operations" true] (if-let [op (rules/operation state id)] (rules/answer 200 op) (rules/answer 404 {}))
    (rules/answer 404 {})))

(defn- ^{:stratum 0} change [state [kind id _ verb :as path] {:keys [arguments] :as body}]
  (case [kind (count path)]
    ["plans" 1] [state (rules/answer 200 (:plan state))]
    ["environments" 1] (let [project (get-in state [:plan :project :id])]
                         (cond
                           (not (contains? (:projects state) project)) [state (rules/answer 404 {})]
                           (= (select-keys (:plan state) [:planRef :planDigest]) arguments) (rules/admit state "create" project nil)
                           :else [state (rules/answer 409 {})]))
    ["environments" 4] (if-let [refused (rules/change-problem (rules/visible state id) verb body)]
                         [state refused]
                         (rules/admit (rules/verb-applied state id verb arguments) verb
                                      (get arguments :destinationProject (get-in state [:environments id :project :id]))
                                      (when (not= "clone" verb) id)))
    ["operations" 3] (let [{:keys [operationRevision cancellable] :as op} (rules/operation state id)]
                       (cond
                         (nil? op) [state (rules/answer 404 {})]
                         (and cancellable (= (:operationRevision arguments) operationRevision)) (rules/admit state "cancel" (get-in state [:owners id]) nil)
                         :else [state (rules/answer 409 {})]))
    [state (rules/answer 404 {})]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} port
  "The `request!` port over `store`. `:outage` in the store loses every
   request, `:lost-reply` only the replies to changes.
   `:refuse` answers every change."
  [store]
  (fn [{:keys [method path headers body] :as request}]
    (let [parts (rest (rest (str/split (first (str/split path #"\?")) #"/")))
          key (into [(last parts) (get headers "Idempotency-Key")] (map #(get-in @store [:capabilities % :id])) [:tenant :operator])
          lost (anomaly/anomaly :unavailable "no reply" {})]
      (swap! store update :calls conj request)
      (cond
        (:outage @store) lost
        (:status @store) (rules/answer (:status @store) {})
        (= :get method) (read-answer @store parts)
        (:refuse @store) (:refuse @store)
        :else
        (let [[earlier-request earlier] (get-in @store [:seen key])
              recorded (get-in earlier [:body :operationId])
              [state reply] (cond
                              (nil? earlier) (change @store parts body)
                              (and recorded (nil? (rules/operation @store recorded))) [@store (rules/answer 404 {})]
                              (= earlier-request [path body]) [@store earlier]
                              :else [@store (rules/answer 409 {})])]
          (reset! store (cond-> state (nil? earlier) (assoc-in [:seen key] [[path body] reply])))
          (if (:lost-reply @store) lost reply))))))
