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
(ns ai.miniforge.connector-jira.impl
  "Implementation functions for the Jira Cloud REST API connector.
   Small composable functions organized in a stratified DAG."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.connector.interface :as connector]
            [ai.miniforge.connector-jira.messages :as msg]
            [ai.miniforge.connector-jira.resources :as resources]
            [ai.miniforge.connector-jira.schema :as schema]
            [ai.miniforge.connector-http.interface :as http]
            [ai.miniforge.response.interface :as response])
  (:import [java.util Base64 UUID]))

;------------------------------------------------------------------------------ Layer 0

;; Handle state
(def ^{:stratum 0} ^:private handles (connector/create-handle-registry))

;; Auth — Jira Cloud uses Basic auth (email:api-token)
(defn- ^{:stratum 0} build-auth-headers
  "Build authorization headers for Jira Cloud.
   Basic auth: Base64(email:api-token)."
  [config {:auth/keys [credential-id]}]
  (let [email (or (:jira/email config) (:auth/email config))
        token credential-id
        encoded (.encodeToString (Base64/getEncoder) (.getBytes (str email ":" token)))]
    {"Authorization" (str "Basic " encoded)
     "Accept"        "application/json"
     "Content-Type"  "application/json"}))

(defn- ^{:stratum 0} validate-auth
  "Validate auth credential reference, returning a localized response anomaly on failure."
  [auth]
  (when-let [auth-anomaly (connector/validate-auth auth)]
    (let [errors (get-in auth-anomaly [:anomaly/data :errors])]
      (response/make-anomaly :anomalies/incorrect
                             (msg/t :jira/auth-invalid {:errors errors})
                             (:anomaly/data auth-anomaly)))))

(defn- ^{:stratum 0} handle-anomaly->response
  "Convert connector handle validation anomalies to the response anomaly shape
   expected by current connector protocol consumers."
  [handle-anomaly]
  (response/make-anomaly :anomalies/not-found
                         (:anomaly/message handle-anomaly)
                         (:anomaly/data handle-anomaly)))

;; HTTP — Jira uses offset pagination (startAt + maxResults), not Link headers.
(defn- ^{:stratum 0} error-response
  [status resp]
  (http/error-response status resp
                       {:rate-limited   (msg/t :jira/rate-limited)
                        :request-failed (fn [s e] (msg/t :jira/request-failed {:status s :error e}))}))

(defn- ^{:stratum 0} require-resource!
  "Look up resource def or throw."
  [schema-name]
  (or (resources/get-resource (keyword schema-name))
      (response/throw-anomaly! :anomalies/not-found
                               (msg/t :jira/resource-unknown {:resource schema-name})
                               {:resource schema-name})))

(defn- ^{:stratum 0} timestamp-value
  [record]
  (or (:updated record)
      (get-in record [:fields :updated])
      (get-in record [:fields :created])))

(defn ^{:stratum 0} do-checkpoint [cursor-state]
  (connector/checkpoint-result cursor-state))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} store-handle! [handle state] (connector/store-handle! handles handle state))

(defn- ^{:stratum 1} remove-handle! [handle] (connector/remove-handle! handles handle))

(defn- ^{:stratum 1} touch-handle! [handle] (connector/touch-handle! handles handle))

(defn- ^{:stratum 1} require-handle
  "Retrieve handle state or return an anomaly."
  [handle]
  (connector/require-handle handles handle
                            {:message (msg/t :jira/handle-not-found {:handle handle})}))

(defn- ^{:stratum 1} resolve-auth-headers
  "Build auth headers from config + auth, defaulting to empty map."
  [config auth]
  (if (:auth/credential-id auth)
    (build-auth-headers config auth)
    {}))

(defn- ^{:stratum 1} do-request
  [url headers query-params]
  (http/do-request url headers query-params error-response))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} fetch-all-pages
  "Fetch all pages from a Jira endpoint using offset pagination.
   response-key is the JSON key containing the records array (e.g. :issues, :values)."
  [handle url headers query-params response-key]
  (loop [start-at   0
         accumulated []]
    (touch-handle! handle)
    (let [params (assoc query-params "startAt" start-at)
          resp   (http/throw-on-failure! (do-request url headers params))
          body   (:body resp)
          records (get body response-key [])
          all-records (into accumulated records)
          total  (get body :total (count all-records))]
      (if (or (empty? records) (>= (count all-records) total))
        all-records
        (recur (count all-records) all-records)))))

;; Lifecycle and source operations
(defn ^{:stratum 2} do-connect
  "Validate config at boundary, register handle."
  [config auth]
  (if-not (:jira/site config)
    (response/make-anomaly :anomalies/incorrect
                           (msg/t :jira/site-required)
                           {:config config})
    (do
      (schema/validate! schema/JiraConfig config)
      (if-let [auth-anomaly (validate-auth auth)]
        auth-anomaly
        (let [handle (str (UUID/randomUUID))
              base-url (resources/build-base-url config)]
          (store-handle! handle {:config       (assoc config :jira/base-url base-url)
                                 :auth-headers (resolve-auth-headers config auth)
                                 :last-request-at nil})
          (connector/connect-result handle))))))

(defn ^{:stratum 2} do-close [handle]
  (remove-handle! handle)
  (connector/close-result))

(defn ^{:stratum 2} do-discover [handle]
  (let [handle-state (require-handle handle)]
    (if (anomaly/anomaly? handle-state)
      (handle-anomaly->response handle-state)
      (connector/discover-result (resources/resource-schemas)))))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} do-extract
  "Extract records from a Jira Cloud API resource.
   Validates records at the API boundary — malformed records from
   the Jira API are filtered out before entering the pipeline."
  [handle schema-name opts]
  (let [handle-state (require-handle handle)]
    (if (anomaly/anomaly? handle-state)
      (handle-anomaly->response handle-state)
      (let [resource-def (require-resource! schema-name)
            resource-key (keyword schema-name)
            {:keys [config auth-headers]} handle-state
            url          (resources/build-url (:jira/base-url config) resource-def config)
            params       (resources/build-query-params resource-def (:extract/cursor opts) opts config)
            response-key (get resource-def :response-key :values)
            raw-records  (fetch-all-pages handle url auth-headers params response-key)
            records      (schema/validate-records resource-key raw-records)
            cursor       (when (= :timestamp-watermark (:cursor-type resource-def))
                           (http/max-timestamp-cursor timestamp-value records))]
        (connector/extract-result records cursor false)))))
