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
(ns ai.miniforge.agent-worker.native.governed-codex
  "The explicit native Codex profile for the sandbox Responses gateway."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json])
  (:import [java.net URI URISyntaxException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} credential-env "MINIFORGE_MODEL_TOKEN")

(defn ^{:stratum 0} credential? [token]
  (and (string? token) (boolean (re-matches #"[A-Za-z0-9_-]{43}" token))))

(defn ^{:stratum 0} session-id? [id]
  (and (string? id) (boolean (re-matches #"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}" id))))

(defn ^{:stratum 0} diagnostic [native result message]
  (if (and (:native/governed-base-url native) (anomaly/anomaly? result))
    (let [data (:anomaly/data result)
          line (:stream/line data)]
      (assoc (select-keys result [:anomaly/type :anomaly/subtype :anomaly/at])
             :anomaly/message message
             :anomaly/data (cond-> {}
                             (and (= :anomalies.agent-worker/stream-unparseable (anomaly/subtype result)) (pos-int? line))
                             (assoc :stream/line line)
                             (true? (:call/may-still-run? data)) (assoc :call/may-still-run? true)
                             (true? (:call/retryable-before-dispatch? data)) (assoc :call/retryable-before-dispatch? true))))
    result))

(def ^{:stratum 0} version-output "codex-cli 0.177.3")

(def ^{:stratum 0} abilities
  "What the profile lets Codex do (`llm/codex-abilities`): no web search or
   image generation, which the model provider would run, and no sub-agents."
  #{:shell :write})

(defn ^{:stratum 0} base-url? [url]
  (when (string? url)
    (try
      (let [uri (URI. url)]
        (and (.getHost uri)
             (or (= "https" (.getScheme uri))
                 (and (= "http" (.getScheme uri)) (= "127.0.0.1" (.getHost uri))))
             (<= -1 (.getPort uri) 65535)
             (= "/v1" (.getRawPath uri))
             (nil? (.getRawUserInfo uri)) (nil? (.getRawQuery uri)) (nil? (.getRawFragment uri))))
      (catch URISyntaxException _ false))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} args [url]
  (into ["--ignore-rules"
         "--disable" "goals" "--disable" "apps" "--disable" "plugins"]
        (mapcat (fn [[k v]] ["-c" (str k "=" (json/generate-string v))]))
        {"model_provider" "miniforge"
         "analytics.enabled" false
         "shell_environment_policy.exclude" [credential-env]
         "model_providers.miniforge.name" "miniforge"
         "model_providers.miniforge.base_url" url
         "model_providers.miniforge.env_key" credential-env
         "model_providers.miniforge.wire_api" "responses"
         "model_providers.miniforge.supports_websockets" false
         "model_providers.miniforge.request_max_retries" 0
         "model_providers.miniforge.stream_max_retries" 0}))

(comment (args "https://model.fixture.invalid/v1"))
