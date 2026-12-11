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
(ns ai.miniforge.agent-worker.native.settings
  "Per-kind native worker settings and the command timeout, read from
   config/agent-worker/native.edn and validated against `schema/NativeConfig`
   when first read."
  (:require
   [ai.miniforge.agent-worker.messages :as msg]
   [ai.miniforge.agent-worker.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-resource "config/agent-worker/native.edn")

(def ^{:stratum 0} default-command-timeout-ms
  "Fallback when the config is silent: every native command returns at once
   (the harness itself runs in the background)."
  30000)

(defn ^{:stratum 0} parsed
  "The EDN at `url`, or the anomaly `validated` gives an invalid config when
   it cannot be read or is not EDN, so a malformed resource answers like an
   invalid one rather than throwing. A plain `try`: this component has no
   slingshot dependency and this is its only catch (dewey 211, exemption 1)."
  [resource url]
  (try
    (edn/read-string (slurp url))
    (catch Exception e
      (anomaly/sub-anomaly :unavailable :anomalies.agent-worker/native-config-invalid
                           (msg/t :anomalies.agent-worker/native-config-invalid)
                           {:config/resource resource :errors {:config/edn [(ex-message e)]}}))))

(defn ^{:stratum 0} validated
  "`config` when it matches `schema/NativeConfig`; otherwise an anomaly whose
   `:errors` name each invalid key, so no worker starts on a bad config."
  [resource config]
  (if (m/validate schema/NativeConfig config)
    config
    (anomaly/sub-anomaly :unavailable :anomalies.agent-worker/native-config-invalid
                         (msg/t :anomalies.agent-worker/native-config-invalid)
                         {:config/resource resource :errors (me/humanize (m/explain schema/NativeConfig config))})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} native-config
  "The native settings, read and validated once. A missing resource leaves no
   settings, so `create` answers worker-unavailable rather than throwing; an
   unreadable or invalid one is the anomaly `parsed` or `validated` returns."
  (delay (when-let [url (io/resource config-resource)]
           (anomaly/let-ok [config (parsed config-resource url)]
             (validated config-resource config)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} timeout-ms []
  (get @native-config :agent-worker/command-timeout-ms default-command-timeout-ms))

(defn ^{:stratum 2} for-kind
  "`kind`'s settings, nil when there are none, or the anomaly an invalid
   config gave."
  [kind]
  (let [loaded @native-config]
    (if (anomaly/anomaly? loaded) loaded (get-in loaded [:agent-worker/native kind]))))
