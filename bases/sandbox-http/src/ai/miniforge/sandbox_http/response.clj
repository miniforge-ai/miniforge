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
(ns ai.miniforge.sandbox-http.response
  "API surface class 2. Emit only local operation paths and trusted projections."
  (:require [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} plain? [value]
  (and (map? value) (not (record? value)) (not (sorted? value))))

(defn- ^{:stratum 0} json-response [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (.getBytes ^String (json/generate-string value) "UTF-8")})

(defn ^{:stratum 0} expired-body [path oldest]
  (when (string? path)
    (when (and (pos-int? oldest) (<= 2 oldest 9007199254740991))
      (when-let [[_ url] (re-matches #"(/v1/operations/[0-9a-f-]{36})/events" path)]
        {"operationUrl" url "oldestAvailable" oldest}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} json-value? [value]
  (cond
    (plain? value)
    (and (every? #(and (or (string? %) (simple-keyword? %))
                       (re-matches #"[a-zA-Z][a-zA-Z0-9]*" (name %))) (keys value))
         (= (count value) (count (into #{} (map name) (keys value))))
         (every? json-value? (vals value)))
    (vector? value) (every? json-value? value)
    :else (or (boolean? value) (string? value) (int? value) (decimal? value)
              (and (float? value) (Double/isFinite (double value))))))

(defn ^{:stratum 1} empty-reply [status]
  (json-response status {}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} render [request result]
  (let [{:keys [status operation-id projection]} (when (plain? result) result)
        mutation (:mutation request)
        path (get-in request [:read :path])]
    (cond
      (and (= 200 status) (or (:read request) (= "/v1/plans" (:path mutation)))
           (= 2 (count result)) (plain? projection) (json-value? projection))
      (json-response 200 projection)

      (and mutation (#{202 422 503} status) (= 2 (count result)) (uuid? operation-id))
      (json-response status {"operationId" (str operation-id) "operationUrl" (str "/v1/operations/" operation-id)})

      (and (= 410 status) (= 2 (count result)) (plain? projection)
           (= projection (expired-body path (get projection "oldestAvailable"))))
      (json-response 410 projection)

      (and (#{400 401 403 404 406 409 422 503} status) (= 1 (count result))) (empty-reply status)
      :else (empty-reply 503))))

(comment (render {} {:status 403}))
