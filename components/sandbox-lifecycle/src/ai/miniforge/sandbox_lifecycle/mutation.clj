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
(ns ai.miniforge.sandbox-lifecycle.mutation
  "Read one bounded Sandbox POST intent. Never intern caller-supplied names."
  (:require
   [ai.miniforge.sandbox-lifecycle.command :as command]
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} route [path]
  (when (string? path)
    (cond
      (= "/v1/plans" path) "plans"
      (= "/v1/environments" path) "environments"
      (re-matches #"/v1/operations/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}/cancel" path) "cancel"
      :else (second (re-matches #"/v1/environments/[A-Za-z0-9_-]{1,256}/actions/(clone|destroy|reset|write-file|exec|preview|revoke-preview)" path)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode [path headers limit data]
  (when (and (vector? headers) (= 1 (count headers)) (string? (first headers))
             (re-matches #"[A-Za-z0-9_-]{1,128}" (first headers))
             (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
    (when-let [valid? (command/validators (route path))]
      (try+
        (let [body (document/read-object data)]
          (when (and (valid? body)
                     (not-any? #(re-find #"\p{Cs}" %) (filter string? (tree-seq coll? seq body))))
            {:path path :key (first headers) :body body}))
        (catch Exception _ nil)))))
