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
   provider."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-admin.rules :as rules]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-answer [state [kind id]]
  (case [kind (some? id)]
    ["capabilities" false] (rules/answer 200 (:capabilities state))
    ["environments" false] (rules/answer 200 {:environments (filterv #(rules/visible state (:environmentId %)) (vals (:environments state)))})
    ["environments" true] (if-let [env (rules/visible state id)] (rules/answer 200 env) (rules/answer 404 {}))
    ["operations" true] (if-let [op (get-in state [:operations id])] (rules/answer 200 op) (rules/answer 404 {}))
    (rules/answer 404 {})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} port
  "The `request!` port over `store`. `:outage` in the store loses the request;
   `:status` answers it with that status alone."
  [store]
  (fn [{:keys [path] :as request}]
    (swap! store update :calls conj request)
    (cond
      (:outage @store) (anomaly/anomaly :unavailable "no reply" {})
      (:status @store) (rules/answer (:status @store) {})
      :else (read-answer @store (rest (rest (str/split (first (str/split path #"\?")) #"/")))))))
