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
(ns ai.miniforge.connector-http.impl
  "Implementation functions for the HTTP connector.
   Pure logic separated from protocol wiring."
  (:require [ai.miniforge.connector.interface :as connector]
            [ai.miniforge.connector-http.pagination :as page]
            [ai.miniforge.connector-http.messages :as msg]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.schema.interface :as schema]
            [babashka.http-client :as http]
            [cheshire.core :as json])
  (:import [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

;; -- Handle state --
(def ^{:stratum 0} ^:private handles (connector/create-handle-registry))

;; -- Auth --
(defn ^{:stratum 0} build-auth-headers
  "Build auth headers from auth config."
  [{:auth/keys [method credential-id]}]
  (case method
    :api-key {"Authorization" (str "Bearer " credential-id)}
    :basic   {"Authorization" (str "Basic " credential-id)}
    {}))

;; -- Rate limiting --
(defn ^{:stratum 0} enforce-rate-limit!
  "Sleep if needed to enforce requests-per-second."
  [handle-state]
  (when-let [rps (get-in handle-state [:config :http/rate-limit :requests-per-second])]
    (when-let [last-req (:last-request-at handle-state)]
      (let [min-interval-ms (/ 1000.0 rps)
            elapsed (- (System/currentTimeMillis) last-req)]
        (when (< elapsed min-interval-ms)
          (Thread/sleep (long (- min-interval-ms elapsed))))))))

;; -- HTTP --
(defn ^{:stratum 0} do-request
  "Execute an HTTP GET request. Returns schema/success or schema/failure."
  [url headers query-params]
  (let [resp (http/get url {:headers      headers
                            :query-params query-params
                            :as           :string
                            :throw        false})
        status (:status resp)]
    (cond
      (<= 200 status 299)
      (schema/success :body (json/parse-string (:body resp) keyword))

      (= 429 status)
      (schema/failure :body (msg/t :http/rate-limited)
                      {:error-type :rate-limited})

      (<= 500 status 599)
      (schema/failure :body (msg/t :http/request-failed {:status status :error (msg/t :http/server-error)})
                      {:error-type :transient})

      :else
      (schema/failure :body (msg/t :http/request-failed {:status status :error (:body resp)})
                      {:error-type :permanent}))))

(defn ^{:stratum 0} extract-records
  "Extract records from response body using configured response-path."
  [body response-path]
  (let [data (if response-path (get-in body response-path) body)]
    (cond
      (sequential? data) (vec data)
      (some? data)       [data]
      :else              [])))

;; -- Pagination helpers --
(defn ^{:stratum 0} build-page-params
  "Build query-params map for the current page."
  [pagination offset cursor-value batch-size]
  (case (:type pagination)
    :offset (page/offset-params pagination offset batch-size)
    :cursor (page/cursor-params pagination cursor-value batch-size)
    {}))

(defn ^{:stratum 0} page-has-more?
  "Determine if more pages exist after this batch."
  [pagination body offset record-count]
  (case (:type pagination)
    :offset (page/has-more-offset? body pagination offset record-count)
    :cursor (some? (page/extract-cursor-value body pagination))
    false))

(defn ^{:stratum 0} next-cursor-value
  "Compute the cursor value for the next page."
  [pagination body offset record-count]
  (case (:type pagination)
    :offset (page/next-offset offset record-count)
    :cursor (page/extract-cursor-value body pagination)
    nil))

(defn ^{:stratum 0} do-checkpoint [cursor-state]
  (connector/checkpoint-result cursor-state))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} get-handle [handle] (connector/get-handle handles handle))

(defn ^{:stratum 1} store-handle! [handle state] (connector/store-handle! handles handle state))

(defn ^{:stratum 1} remove-handle! [handle] (connector/remove-handle! handles handle))

(defn ^{:stratum 1} touch-handle! [handle] (connector/touch-handle! handles handle))

(defn- ^{:stratum 1} fetch-single
  "Fetch one page of records for a single query-params set.
   Returns the records vector."
  [url headers base-query-params response-path pagination opts]
  (let [batch-size   (or (:extract/batch-size opts) (get pagination :page-size 100))
        cursor-value (get-in opts [:extract/cursor :cursor/value])
        offset       (or cursor-value 0)
        query-params (merge base-query-params
                            (build-page-params pagination offset cursor-value batch-size))
        resp         (do-request url headers query-params)]
    (if-not (:success? resp)
      (response/make-anomaly :anomalies/unavailable
                             (str (:error resp))
                             {:error-type (:error-type resp)})
      (let [body     (:body resp)
            records  (extract-records body response-path)
            has-more (page-has-more? pagination body offset (count records))
            next-val (next-cursor-value pagination body offset (count records))
            cursor   (when next-val
                       {:cursor/type  (get pagination :type :offset)
                        :cursor/value next-val})]
        {:records records :cursor cursor :has-more has-more}))))

;------------------------------------------------------------------------------ Layer 2

;; -- Lifecycle --
(defn ^{:stratum 2} do-connect
  "Validate config, register handle. Returns connect-result."
  [config auth]
  (let [base-url (:http/base-url config)
        endpoint (:http/endpoint config)]
    (cond
      (nil? base-url) (response/make-anomaly :anomalies/incorrect
                                             (msg/t :http/base-url-required)
                                             {:config config})
      (nil? endpoint) (response/make-anomaly :anomalies/incorrect
                                             (msg/t :http/endpoint-required)
                                             {:config config})

      :else
      (let [handle       (str (UUID/randomUUID))
            auth-headers (if (and auth (:auth/method auth))
                           (build-auth-headers auth)
                           {})]
        (store-handle! handle {:config       config
                               :auth-headers auth-headers
                               :last-request-at nil})
        (connector/connect-result handle)))))

(defn ^{:stratum 2} do-close [handle]
  (remove-handle! handle)
  (connector/close-result))

;; -- Source --
(defn ^{:stratum 2} do-discover [handle]
  (if-let [{:keys [config]} (get-handle handle)]
    (connector/discover-result [{:schema/name    (:http/endpoint config)
                                 :schema/base-url (:http/base-url config)}])
    (response/make-anomaly :anomalies/not-found
                           (msg/t :http/handle-not-found {:handle handle})
                           {:handle handle})))

(defn ^{:stratum 2} do-extract
  "Fetch records from the HTTP API.
   If the handle's config contains :batch/param-sets, fetches all param sets
   in parallel via pmap, enriching each record with its param-set keys.
   Otherwise fetches a single page."
  [handle opts]
  (if-let [handle-state (get-handle handle)]
    (let [{:keys [config auth-headers]} handle-state
          url           (str (:http/base-url config) (:http/endpoint config))
          headers       (merge (:http/headers config {}) auth-headers)
          pagination    (:http/pagination config)
          base-qp       (:http/query-params config {})
          response-path (:http/response-path config)]

      (if-let [param-sets (:batch/param-sets config)]
        ;; Batch mode: pmap over param sets, enrich records with param keys
        (letfn [(fetch-and-enrich [params]
                  (let [result (fetch-single
                                url headers
                                (merge base-qp params)
                                response-path pagination opts)]
                    (if (response/anomaly-map? result)
                      result
                      (mapv #(merge % params) (:records result)))))]
          (let [results (doall (pmap fetch-and-enrich param-sets))]
            (if-let [anomaly (first (filter response/anomaly-map? results))]
              anomaly
              (let [all-records (vec (apply concat results))]
                (touch-handle! handle)
                (connector/extract-result all-records nil false)))))

        ;; Single mode: one fetch with pagination
        (do
          (enforce-rate-limit! handle-state)
          (let [result (fetch-single url headers base-qp response-path pagination opts)]
            (if (response/anomaly-map? result)
              result
              (let [{:keys [records cursor has-more]} result]
                (touch-handle! handle)
                (connector/extract-result records cursor has-more)))))))

    (response/make-anomaly :anomalies/not-found
                           (msg/t :http/handle-not-found {:handle handle})
                           {:handle handle})))
