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
(ns ai.miniforge.worker-model-http.interface
  "API surface class 1. A scoped Responses endpoint for the native Codex worker."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.worker-model-http.provider :as provider]
   [ai.miniforge.worker-model-http.request :as request]
   [ai.miniforge.worker-model-http.response :as response]
   [ai.miniforge.worker-model-http.route :as route]
   [ai.miniforge.worker-model.interface :as model]
   [malli.core :as m]
   [org.httpkit.server :as http]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path "/v1/responses")

(def ^{:stratum 0} ^:private max-body-bytes (* 1024 1024))

(def ^{:stratum 0} ^:private max-header-line-bytes 16384)

(def ^{:stratum 0} ^:private provider-config "config/worker-model-http/provider.edn")

(def ^{:stratum 0} ^:private TimeoutMs [:int {:min 1 :max Integer/MAX_VALUE}])

(def ^{:stratum 0} normalize-request
  "Canonical provider input the trusted host uses for the approval digest."
  request/provider-input)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private ProviderSettings
  [:map {:closed true}
   [:provider/connect-timeout-ms TimeoutMs]
   [:provider/read-timeout-ms TimeoutMs]])

(defn ^{:stratum 1} listen-loopback!
  "Serve locally behind the deployment's authenticated TLS boundary, or
   directly for a local fixture. The returned http-kit server is closeable
   with http-kit server-stop!."
  [handler port]
  (http/run-server handler {:ip "127.0.0.1" :port port :max-body max-body-bytes
                            :max-line max-header-line-bytes :legacy-return-value? false}))

(defn ^{:stratum 1} handler
  "Build a Ring handler for the pinned :native-codex-responses profile.
   prepare! authenticates the bearer for a live workload before allocating
   anything. It resolves or prepares one durable signed effect for this
   workload and exact normalized input, returning the same UUID on retry.
   The worker-model ports independently reauthenticate and check current
   grant, data policy, and lease at dispatch. Supply openai-provider as
   :generate! in a real composition. Never log request bodies or
   bearer values at the listener."
  [ports prepare! profile]
  (let [configured? (and (fn? prepare!) (= :native-codex-responses (:model/profile profile))
                         (m/validate model/Profile profile) (m/validate model/Ports ports))]
    (fn [{:keys [request-method uri query-string] :as incoming}]
      (cond
        (or (not= uri path) (some? query-string)) (response/error 404 "model_route_not_found")
        (not= :post request-method) (response/error 405 "model_method_not_allowed")
        (not configured?) (response/error 503 "model_authority_unavailable")
        :else (route/responses! ports prepare! profile incoming max-body-bytes)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} openai-provider
  "Build the trusted provider port with the service's own key. Deployments
   can supply validated EDN settings in place of the shipped settings.
   Invalid credentials or settings leave the port unavailable."
  ([api-key] (openai-provider api-key (config/read-config-resource-or provider-config nil)))
  ([api-key settings]
   (when (and (string? api-key) (re-matches #"[A-Za-z0-9_-]+" api-key)
              (m/validate ProviderSettings settings))
     (partial provider/generate! api-key settings))))

(defn ^{:stratum 2} hosted-handler
  "Serve a pinned profile using worker-model's hosted-authority composition."
  [{:keys [ports prepare!]} profile]
  (handler ports prepare! profile))

(comment ::sandbox-responses)
