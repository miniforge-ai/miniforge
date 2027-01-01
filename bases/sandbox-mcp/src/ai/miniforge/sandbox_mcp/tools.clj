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
(ns ai.miniforge.sandbox-mcp.tools
  "API surface class 2. Closed Sandbox tool inputs for an authenticated session."
  (:require [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} fields
  {"operationId" [36 "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"]
   "environmentId" [256 "[a-zA-Z0-9_-]+"]
   "project" [256 "[a-zA-Z0-9_-]+"]
   "idempotencyKey" [128 "[a-zA-Z0-9_-]+"]
   "definition" [256 "[a-zA-Z0-9_-][a-zA-Z0-9_.-]*/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*"]
   "definitionVersion" [256 "[a-zA-Z0-9_-][a-zA-Z0-9_.+-]*"]})

(def ^{:private true :stratum 0} inputs
  (array-map "sandbox_list_definitions" []
             "sandbox_inspect" ["environmentId"]
             "sandbox_status" ["operationId"]
             "sandbox_plan" ["project" "definition" "definitionVersion" "idempotencyKey"]))

(defn- ^{:stratum 0} closed? [item required]
  (and (map? item) (not (record? item)) (not (sorted? item))
       (= (count item) (count required)) (every? #(contains? item %) required)))

(defn- ^{:stratum 0} review [args]
  (let [body {"version" "1.0" "arguments" (dissoc args "idempotencyKey")}]
    [:plan (get args "idempotencyKey") (.getBytes ^String (json/generate-string body) "UTF-8")]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} schema [key]
  (let [[limit pattern] (fields key)]
    [key {:type "string" :minLength 1 :maxLength limit :pattern (str "^" pattern "$")}]))

(defn- ^{:stratum 1} valid? [args key]
  (let [[limit pattern] (fields key)
        value (get args key)]
    (and (string? value) (<= 1 (count value) limit) (re-matches (re-pattern pattern) value))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} definitions
  "Local read and dry-run profile. Discovery carries no permissions."
  []
  (mapv (fn [[tool required]]
          {:name tool :inputSchema {:type "object" :properties (into {} (map schema) required)
                                    :additionalProperties false :required required}})
        inputs))

(defn ^{:stratum 2} command
  "Translate duplicate-free, bounded tools/call params to one Sandbox client command.
   Nil refuses. The service must authorize each invocation for the acting agent."
  [params]
  (when (or (closed? params ["name"]) (closed? params ["name" "arguments"]))
    (let [tool (get params "name")
          required (when (string? tool) (inputs tool))
          args (get params "arguments" {})]
      (when (and required (closed? args required) (every? (partial valid? args) required))
        (case tool
          "sandbox_list_definitions" [:catalog]
          "sandbox_inspect" [:inspect (get args "environmentId")]
          "sandbox_status" [:status (parse-uuid (get args "operationId"))]
          "sandbox_plan" (review args))))))

(comment (definitions))
