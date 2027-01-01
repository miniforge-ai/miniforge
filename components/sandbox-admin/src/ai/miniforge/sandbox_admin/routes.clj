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
(ns ai.miniforge.sandbox-admin.routes
  "Which page answers a method and path. Anything not listed has no page."
  (:require
   [ai.miniforge.sandbox-admin.actions :as actions]
   [ai.miniforge.sandbox-admin.pages :as pages]
   [ai.miniforge.sandbox-admin.schema :as schema]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} route
  "The page `method` and `uri` name, with its required operation and path parameters."
  [method uri]
  (let [[_ kind id verb & more] (str/split uri #"/" -1)
        target [method kind (some? id) (some? verb)]]
    (when (and (nil? more) (or (nil? id) (m/validate schema/Reference id)))
      (condp = target
        [:get "" false false] [pages/listing "list" {}]
        [:get "catalog" false false] [pages/catalog "catalog" {}]
        [:post "plans" false false] [pages/plan! "plan" {}]
        [:post "environments" false false] [pages/create! "create" {}]
        [:get "environments" true false] [pages/detail "inspect" {:id id}]
        [:get "operations" true false] [pages/operation "status" {:id id}]
        [:post "operations" true true] (when (= "cancel" verb) [pages/cancel! "cancel" {:id id}])
        [:get "environments" true true] (when (actions/verbs verb) [pages/confirm verb {:id id :verb verb}])
        [:post "environments" true true] (when (actions/verbs verb) [pages/act! verb {:id id :verb verb}])
        nil))))
