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
(ns ai.miniforge.job-service-http.listener
  "The HTTP listener for the v1 Ring handler. The runner and its durable store are owned by the service composition."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.interface :as api]
   [ai.miniforge.job-service-http.listener-config :as config]
   [org.httpkit.server :as http]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} start-server [handler {:keys [host port max-body-bytes max-header-line-bytes]}]
  (try+
    (http/run-server handler {:ip host :port port :max-body max-body-bytes :max-line max-header-line-bytes
                              :server-header nil :legacy-return-value? false})
    (catch Error _ (throw+))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) (throw+))
    (catch Object _
      (config/fault :anomalies.job-service-http/listen-failed :config/listen-failed))))

(defn- ^{:stratum 0} stop-fn [server shutdown-wait-ms]
  (let [stopping (delay (http/server-stop! server {:timeout shutdown-wait-ms}))]
    (fn []
      (if-let [stopped @stopping]
        (true? (deref stopped shutdown-wait-ms false))
        (= :stopped (http/server-status server))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start!
  "Start the listener for a configured job service. Returns the bound port
   and an idempotent stop function, or an anomaly before accepting requests."
  ([service] (start! service nil))
  ([service source]
   (anomaly/let-ok [settings (config/load-settings source)
                    handler (api/handler service settings)
                    server (start-server handler settings)]
     {:host (:host settings)
      :port (http/server-port server)
      :stop! (stop-fn server (:shutdown-wait-ms settings))})))

(comment
  ((:stop! (start! {} (java.io.StringReader.
                       "{:host \"127.0.0.1\" :port 0 :max-body-bytes 65536 :max-header-line-bytes 8192 :shutdown-wait-ms 1000}")))))
