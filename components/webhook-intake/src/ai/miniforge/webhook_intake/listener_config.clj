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
(ns ai.miniforge.webhook-intake.listener-config
  "Configuration-as-data for the intake's HTTP listener. The values live
   in config/webhook-intake/listener.edn; the defs here are the fallbacks
   when that resource is absent. A resource that is not an EDN map or
   fails config-schema refuses the start."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.webhook-intake.messages :as messages]
            [clojure.java.io :as io]
            [malli.core :as m]
            [malli.error :as me]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-resource
  "Classpath EDN holding the listener limits."
  "config/webhook-intake/listener.edn")

(def ^{:stratum 0} max-body-bytes-ceiling
  "Highest body limit config may set (25 MiB). GitHub sends no webhook
   payload over 25 MB, so a higher limit would only let other clients
   make the listener hold more in memory."
  (* 25 1024 1024))

(def ^{:stratum 0} default-stop-timeout-ms
  "Fallback wait for requests in flight when the listener stops (5 s),
   so a delivery being handled is not cut off when the trigger stops."
  5000)

(def ^{:stratum 0} default-max-body-bytes
  "Fallback largest request body accepted (5 MiB; http-kit answers 413
   above it). The deliveries the intake maps are a few KB."
  (* 5 1024 1024))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} config-schema
  "Shape of config-resource."
  [:map {:closed true}
   [:webhook-intake/stop-timeout-ms {:optional true} pos-int?]
   [:webhook-intake/max-body-bytes {:optional true} [:int {:min 1 :max max-body-bytes-ceiling}]]])

(defn ^{:stratum 1} stop-timeout-ms
  "How long stopping the listener waits for requests in flight, from
   `config`."
  [config]
  (get config :webhook-intake/stop-timeout-ms default-stop-timeout-ms))

(defn ^{:stratum 1} max-body-bytes
  "Largest request body the listener accepts, from `config`."
  [config]
  (get config :webhook-intake/max-body-bytes default-max-body-bytes))

(defn ^{:stratum 1} read-resource
  "The map in config-resource, or {} when the resource is absent. Throws an
   :invalid-input anomaly naming the parse error when it is present but
   not an EDN map."
  []
  (if (io/resource config-resource)
    (try+ (config/load-config-resource config-resource)
          (catch [:config/resource config-resource] _
            (let [t (:throwable &throw-context)
                  reason (ex-message (or (ex-cause t) t))
                  message (messages/system-t :intake/config-unreadable {:resource config-resource :reason reason})]
              (throw+ (anomaly/anomaly :invalid-input message {:config/resource config-resource}) message))))
    {}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-config
  "The listener config from read-resource, or `from-resource` when given;
   {} when the resource is absent, so the fallbacks apply. Throws an
   :invalid-input anomaly naming each key that fails config-schema."
  ([] (load-config (read-resource)))
  ([from-resource]
   (when-let [errors (me/humanize (m/explain config-schema from-resource))]
     (let [listed (binding [*print-namespace-maps* false] (pr-str errors))
           message (messages/system-t :intake/config-invalid {:resource config-resource :errors listed})]
       (throw+ (anomaly/anomaly :invalid-input message {:config/resource config-resource :config/errors errors})
               message)))
   from-resource))
