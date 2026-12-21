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
(ns ai.miniforge.job-service-http.interface
  "API surface class 3. A Ring handler for the opt-in job service's v1 JSON API."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.dispatch :as dispatch]
   [ai.miniforge.job-service-http.request :as request]
   [ai.miniforge.job-service-http.response :as response]
   [ai.miniforge.job-service-http.routes :as routes]
   [ai.miniforge.job-service-http.signed :as signed]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} wrong-method [allowed]
  (assoc-in (response/error :invalid-request :error/method-not-allowed response/method-not-allowed)
            [:headers "Allow"] (str/join ", " (sort (map request/method-name allowed)))))

(defn- ^{:stratum 0} authenticated-route [svc route ring-request query limit]
  (let [bytes (request/read-body (:body ring-request) limit)]
    (cond
      (nil? bytes) (response/error :invalid-request)
      (> (alength ^bytes bytes) limit) (request/too-large)
      :else (let [view (request/view ring-request bytes)]
              (dispatch/respond svc route (signed/material view) view query)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} handle [svc limit {:keys [request-method uri query-string] :as ring-request}]
  (let [route (routes/matched request-method uri)
        query (routes/query (get route :query #{}) query-string)]
    (cond
      (nil? route) (response/error :not-found)
      (:allowed route) (wrong-method (:allowed route))
      (nil? query) (response/error :invalid-request)
      (:public? route) (dispatch/respond svc route nil nil query)
      :else (authenticated-route svc route ring-request query limit))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handler
  "Return the v1 Ring handler, or an anomaly for an unusable byte limit. The
   listener supplies raw Ring URI, query, lowercase headers and body bytes."
  [svc {:keys [max-body-bytes]}]
  (if (and (pos-int? max-body-bytes) (< max-body-bytes Integer/MAX_VALUE))
    (partial handle svc max-body-bytes)
    (anomaly/sub-anomaly :invalid-input :anomalies.job-service-http/invalid-body-limit
                         (response/t :config/invalid-body-limit) {})))

(comment
  ((handler {} {:max-body-bytes 1024}) {:request-method :get :uri "/v1/health/live"}))
