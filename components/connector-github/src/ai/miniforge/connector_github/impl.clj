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
(ns ai.miniforge.connector-github.impl
  "Implementation functions for the GitHub REST API connector."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.connector.interface :as connector]
            [ai.miniforge.connector-github.messages :as msg]
            [ai.miniforge.connector-github.resources :as resources]
            [ai.miniforge.connector-github.schema :as gh-schema]
            [ai.miniforge.connector-http.interface :as http]
            [ai.miniforge.response.interface :as response])
  (:import [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

;; -- Handle state --
(def ^{:stratum 0} ^:private handles (connector/create-handle-registry))

;; -- Auth --
(defn- ^{:stratum 0} build-auth-headers
  "Build authorization headers from auth config.
   Supports :api-key (Bearer token) and :oauth2 (Bearer token)."
  [{:auth/keys [method credential-id]}]
  (case method
    :api-key {"Authorization" (str "Bearer " credential-id)}
    :oauth2  {"Authorization" (str "Bearer " credential-id)}
    {}))

;; -- Rate limiting --
;; Uses response-header-driven rate limiting via connector-http/rate-limit.
;; GitHub returns x-ratelimit-remaining and x-ratelimit-reset on every response.
(def ^{:stratum 0} ^:private github-rate-headers
  {:remaining "x-ratelimit-remaining"
   :reset     "x-ratelimit-reset"
   :limit     "x-ratelimit-limit"})

;; -- Record filters --
(defn- ^{:stratum 0} issue-not-pr?
  "Predicate: true if a GitHub issue record is NOT a pull request.
   GitHub's /issues endpoint returns PRs mixed in — they have a :pull_request key."
  [record]
  (nil? (:pull_request record)))

;; -- HTTP helpers --
(defn- ^{:stratum 0} github-headers
  "Merge auth headers with GitHub-required headers."
  [auth-headers]
  (merge auth-headers
         {"Accept"               "application/vnd.github+json"
          "X-GitHub-Api-Version" "2022-11-28"}))

(defn- ^{:stratum 0} error-response
  [status resp]
  (http/error-response status resp
                       {:rate-limited   (msg/t :github/rate-limited)
                        :request-failed (fn [s e] (msg/t :github/request-failed {:status s :error e}))}))

(defn- ^{:stratum 0} final-cursor
  [resource-def records]
  (http/last-record-cursor resource-def records))

(defn- ^{:stratum 0} page-fetch-result
  [records cursor]
  {:records records
   :cursor  cursor})

(defn- ^{:stratum 0} timestamp-value
  "Extract the most recent timestamp from a record.
   Reviews use :submitted_at; other resources use :updated_at/:created_at."
  [record]
  (or (:updated_at record)
      (:created_at record)
      (:submitted_at record)))

(defn- ^{:stratum 0} enrich-review
  [pull review]
  (assoc review
         :pull_number (:number pull)
         :pull_id (:id pull)
         :pull_title (:title pull)
         :pull_html_url (:html_url pull)
         :pull_state (:state pull)))

(defn- ^{:stratum 0} require-resource!
  "Look up resource def or throw."
  [schema-name]
  (or (resources/get-resource (keyword schema-name))
      (response/throw-anomaly! :anomalies/not-found
                               (msg/t :github/resource-unknown {:resource schema-name})
                               {:resource schema-name})))

(defn- ^{:stratum 0} validation-errors
  "Extract errors from a validation result, centralizing knowledge of the :errors key."
  [result]
  (:errors result))

(defn- ^{:stratum 0} connector-anomaly->response
  "Convert connector validation anomalies to the response anomaly shape
   expected by current connector protocol consumers."
  [category message anomaly]
  (response/make-anomaly category message (:anomaly/data anomaly)))

(defn ^{:stratum 0} do-checkpoint
  "Persist cursor state. Returns checkpoint-result."
  [cursor-state]
  (connector/checkpoint-result cursor-state))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} get-handle [handle] (connector/get-handle handles handle))

(defn ^{:stratum 1} store-handle! [handle state] (connector/store-handle! handles handle state))

(defn ^{:stratum 1} remove-handle! [handle] (connector/remove-handle! handles handle))

(defn ^{:stratum 1} touch-handle! [handle] (connector/touch-handle! handles handle))

(defn- ^{:stratum 1} update-rate-limits!
  "Parse rate limit headers from a response and store in handle state."
  [handle response-headers]
  (when-let [info (http/parse-rate-headers response-headers github-rate-headers)]
    (http/update-rate-state! handles handle info)))

(defn- ^{:stratum 1} filter-issues
  "Filter PRs from issues endpoint results. Only applied to :issues resource."
  [resource-key records]
  (if (= :issues resource-key)
    (filterv issue-not-pr? records)
    records))

(defn- ^{:stratum 1} do-request
  [url headers query-params]
  (http/do-request url headers query-params error-response))

;; -- Helpers --
(defn- ^{:stratum 1} require-handle
  "Retrieve handle state or return an anomaly."
  [handle]
  (connector/require-handle handles handle
                            {:message (msg/t :github/handle-not-found {:handle handle})}))

(defn- ^{:stratum 1} validate-connect
  "Validate config and auth sequentially.

   Returns nil on success. Returns a response anomaly map for config
   or auth validation failures."
  [config auth]
  (let [config-result (gh-schema/validate-config config)]
    (cond
      (gh-schema/invalid? config-result)
      (let [errs (validation-errors config-result)]
        (response/make-anomaly :anomalies/incorrect
                               (msg/t :github/config-invalid {:errors errs})
                               {:errors errs}))

      (and (nil? (:github/org config)) (nil? (:github/owner config)))
      (response/make-anomaly :anomalies/incorrect
                             (msg/t :github/owner-or-org-required)
                             {:config config})

      :else
      (when-let [auth-anomaly (connector/validate-auth auth)]
        (let [errors (get-in auth-anomaly [:anomaly/data :errors])]
          (connector-anomaly->response :anomalies/incorrect
                                       (msg/t :github/auth-invalid {:errors errors})
                                       auth-anomaly))))))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} response-records
  [resource-key resp]
  (filter-issues resource-key (http/coerce-records (:body resp))))

;; -- Lifecycle --
(defn ^{:stratum 2} do-connect
  "Validate config and auth, register handle.

   Returns a connect-result map on success or a response anomaly map when
   config validation fails."
  [config auth]
  (if-let [anomaly (validate-connect config auth)]
    anomaly
    (let [handle       (str (UUID/randomUUID))
          base-url     (get config :github/base-url "https://api.github.com")
          auth-headers (if (:auth/method auth) (build-auth-headers auth) {})]
      (store-handle! handle {:config          (assoc config :github/base-url base-url)
                             :auth-headers    auth-headers
                             :last-request-at nil})
      (connector/connect-result handle))))

(defn ^{:stratum 2} do-close
  "Remove handle state. Returns close-result."
  [handle]
  (remove-handle! handle)
  (connector/close-result))

;; -- Source --
(defn ^{:stratum 2} do-discover
  "Return available resource schemas based on config."
  [handle]
  (let [handle-state (require-handle handle)]
    (if (anomaly/anomaly? handle-state)
      (connector-anomaly->response :anomalies/not-found
                                   (:anomaly/message handle-state)
                                   handle-state)
      (connector/discover-result (resources/resource-schemas)))))

;------------------------------------------------------------------------------ Layer 3

(defn- ^{:stratum 3} fetch-all-pages
  [handle resource-key resource-def headers url query-params]
  (loop [next-request-url url
         next-query-params query-params
         accumulated []]
    (http/acquire-permit! handles handle {})
    (let [resp (http/throw-on-failure! (do-request next-request-url headers next-query-params))]
      (update-rate-limits! handle (:headers resp))
      (touch-handle! handle)
      (if (:not-modified resp)
        (page-fetch-result [] nil)
        (let [page-records (response-records resource-key resp)
              all-records  (into accumulated page-records)]
          (if-let [next-link (http/next-url resp)]
            (recur next-link nil all-records)
            (page-fetch-result all-records
                               (final-cursor resource-def all-records))))))))

;------------------------------------------------------------------------------ Layer 4

(defn- ^{:stratum 4} resource-records
  [handle resource-key resource-def config headers cursor opts]
  (let [url          (resources/build-url (:github/base-url config) resource-def config)
        query-params (resources/build-query-params resource-def cursor opts)]
    (:records (fetch-all-pages handle resource-key resource-def headers url query-params))))

;------------------------------------------------------------------------------ Layer 5

(defn- ^{:stratum 5} pull-review-records
  [handle reviews-resource config headers cursor opts pull]
  (let [review-config (assoc config :github/pull-number (:number pull))
        records       (resource-records handle :reviews reviews-resource review-config headers nil opts)]
    (->> records
         (map #(enrich-review pull %))
         (filter #(http/after-cursor? timestamp-value cursor %)))))

;------------------------------------------------------------------------------ Layer 6

(defn- ^{:stratum 6} extract-reviews
  [handle config headers cursor opts]
  (let [pulls-resource (resources/get-resource :pulls)
        pulls          (resource-records handle :pulls pulls-resource config headers cursor opts)
        reviews        (->> pulls
                            (mapcat #(pull-review-records handle
                                                          (resources/get-resource :reviews)
                                                          config
                                                          headers
                                                          cursor
                                                          opts
                                                          %))
                            (http/sort-by-timestamp timestamp-value)
                            vec)]
    (connector/extract-result reviews (http/max-timestamp-cursor timestamp-value reviews) false)))

;------------------------------------------------------------------------------ Layer 7

(defn ^{:stratum 7} do-extract
  "Extract records from a GitHub API resource."
  [handle schema-name opts]
  (let [handle-state (require-handle handle)]
    (if (anomaly/anomaly? handle-state)
      (connector-anomaly->response :anomalies/not-found
                                   (:anomaly/message handle-state)
                                   handle-state)
      (let [resource-def (require-resource! schema-name)
            resource-key (keyword schema-name)
            {:keys [config auth-headers]} handle-state
            cursor       (:extract/cursor opts)
            headers      (github-headers auth-headers)]
        (if (= "reviews" schema-name)
          (extract-reviews handle config headers cursor opts)
          (let [url          (resources/build-url (:github/base-url config) resource-def config)
                query-params (resources/build-query-params resource-def cursor opts)
                {:keys [records cursor]} (fetch-all-pages handle resource-key resource-def headers url query-params)]
            (connector/extract-result records cursor false)))))))
