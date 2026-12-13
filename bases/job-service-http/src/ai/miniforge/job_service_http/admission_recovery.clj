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
(ns ai.miniforge.job-service-http.admission-recovery
  "Retry admission in scopes confirmed by the deployment's trusted supervisor."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.response :as response]
   [ai.miniforge.job-service.interface :as service]
   [malli.core :as m])
  (:import
   [java.util.concurrent ScheduledThreadPoolExecutor ThreadFactory TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Settings
  [:map {:closed true}
   [:interval-ms [:int {:min 1}]]
   [:list-scopes! fn?]
   [:authorize! fn?]
   [:report! {:optional true} fn?]])

(defn- ^{:stratum 0} scheduler []
  (ScheduledThreadPoolExecutor.
   1 (reify ThreadFactory
       (newThread [_ task] (doto (Thread. ^Runnable task "job-admission-recovery") (.setDaemon true))))))

(defn- ^{:stratum 0} recovery-pass! [svc {:keys [list-scopes! authorize! report!]}]
  (try
    (when (:readiness/write? (service/readiness svc))
      (let [scopes (list-scopes!)]
        (when (sequential? scopes)
          (doseq [scope scopes
                  :while (not (.isInterrupted (Thread/currentThread)))]
            (let [answer (service/recover-admitted! svc scope authorize!)]
              (when report! (report! answer)))))))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)))
    (catch Exception e
      (binding [*out* *err*]
        (println "Job admission recovery could not complete a pass" (.getName (class e)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} invalid [settings]
  (when-not (m/validate Settings settings)
    (anomaly/sub-anomaly :invalid-input :anomalies.job-service-http/invalid-recovery
                         (response/t :config/invalid-recovery) {})))

(defn ^{:stratum 1} start! [svc settings]
  (let [pool (scheduler)
        interval (long (:interval-ms settings))]
    (.scheduleWithFixedDelay pool ^Runnable #(recovery-pass! svc settings) interval interval TimeUnit/MILLISECONDS)
    #(.shutdownNow pool)))

(comment
  (invalid {}))
