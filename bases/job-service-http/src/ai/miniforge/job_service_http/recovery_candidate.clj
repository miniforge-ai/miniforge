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
(ns ai.miniforge.job-service-http.recovery-candidate
  "Reconcile one exact job admission or control and report its result."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.diagnostics :as diagnostics]
   [ai.miniforge.job-service-http.response :as response]
   [ai.miniforge.job-service.interface :as service]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ready? [svc]
  (and (not (.isInterrupted (Thread/currentThread)))
       (service/control-write-ready? svc)
       (not (.isInterrupted (Thread/currentThread)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} control-result! [svc reconcile-control! {:keys [scope run-id control-id]}]
  (let [fence (:write-fence! svc)
        refused (anomaly/sub-anomaly :unavailable :anomalies.job-service-http/recovery-fence-refused
                                     (response/t :error/not-write-ready) {:job-service/error :not-write-ready})
        admitted (if fence (fence (constantly true) refused) refused)]
    (cond
      (not (true? admitted)) admitted
      (ready? svc) (reconcile-control! svc scope run-id control-id)
      :else refused)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reconcile-and-report! [svc {:keys [authorize! reconcile-control! report!]}
                                           {:keys [scope run-id control-id running?] :as candidate}]
  (let [answer (cond
                 control-id {:recovery/run-id run-id :recovery/control-id control-id
                             :recovery/result (control-result! svc reconcile-control! candidate)}
                 running? (service/recover-running-run! svc scope run-id authorize!)
                 :else (service/recover-admitted-run! svc scope run-id authorize!))]
    (diagnostics/report-result! report! answer)
    (or (not= :not-write-ready (get-in answer [:recovery/result :anomaly/data :job-service/error]))
        (and (nil? control-id) (ready? svc) (not (:readiness/write? (service/readiness svc)))))))

(comment
  (ready? {}))
