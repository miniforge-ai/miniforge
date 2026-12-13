;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service-http.main
  "Process entry point for a trusted deployment of the hosted job service."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.composition :as composition]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} serve-until-shutdown! [running]
  (let [stopped (promise)
        stop (fn []
               (try
                 ((:stop! running))
                 (finally (deliver stopped true))))]
    (try
      (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable stop "job-service-shutdown"))
      (catch IllegalStateException _
        (stop)))
    @stopped))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main
  "Start with a trusted deployment factory on the classpath. The factory
   receives the operator's configuration path and returns composition ports."
  [& [factory settings & extra]]
  (when-not (and factory settings (empty? extra)
                 (re-matches #"[A-Za-z0-9._-]+/[A-Za-z0-9._!?-]+" factory))
    (throw (ex-info "Expected a deployment factory namespace/name and a settings path" {})))
  (let [make-ports (some-> (requiring-resolve (symbol factory)) deref)
        _ (when-not (fn? make-ports)
            (throw (ex-info "No deployment factory function found" {})))
        running (composition/start! (make-ports settings))]
    (if (anomaly/anomaly? running)
      (throw (ex-info "Hosted job service could not start" {:subtype (anomaly/subtype running)}))
      (serve-until-shutdown! running))))

(comment
  (resolve '-main))
