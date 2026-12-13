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
  "Retry one page of admissions or controls from a trusted candidate source."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.diagnostics :as diagnostics]
   [ai.miniforge.job-service-http.response :as response]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.messages.interface :as messages]
   [malli.core :as m])
  (:import
   [java.util.concurrent ScheduledThreadPoolExecutor ThreadFactory TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} log-message
  (messages/create-translator "config/job-service-http/messages/system.edn" :job-service-http/system))

(def ^{:stratum 0} Settings
  [:map {:closed true}
   [:interval-ms [:int {:min 1}]]
   [:page-size [:int {:min 1 :max 256}]]
   [:shutdown-wait-ms [:int {:min 1}]]
   [:read-page! fn?]
   [:authorize! fn?]
   [:reconcile-control! {:optional true} fn?]
   [:report! {:optional true} fn?]])

(defn- ^{:stratum 0} scheduler []
  (ScheduledThreadPoolExecutor.
   1 (reify ThreadFactory
       (newThread [_ task] (doto (Thread. ^Runnable task "job-service-recovery") (.setDaemon true))))))

(def ^{:stratum 0} Page
  [:map {:closed true}
   [:candidates [:vector [:map {:closed true}
                         [:scope [:vector {:min 1} :string]]
                         [:run-id :uuid]
                         [:control-id {:optional true} :uuid]]]]
   [:next-cursor [:maybe :string]]])

(defn- ^{:stratum 0} ready? [svc]
  (and (not (.isInterrupted (Thread/currentThread)))
       (:readiness/write? (service/readiness svc))
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} stop! [^ScheduledThreadPoolExecutor pool wait-ms]
  (.shutdownNow pool)
  (try
    (.awaitTermination pool wait-ms TimeUnit/MILLISECONDS)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      false)))

(defn- ^{:stratum 0} reconcile-candidate! [svc {:keys [authorize! reconcile-control!]}
                                          {:keys [scope run-id control-id]}]
  (if control-id
    (let [refused (anomaly/sub-anomaly :unavailable :anomalies.job-service-http/recovery-fence-refused
                                       (response/t :error/not-write-ready) {:job-service/error :not-write-ready})]
      {:recovery/run-id run-id :recovery/control-id control-id
       :recovery/result (if-let [fence (:write-fence! svc)]
                          (let [admitted (fence (constantly true) refused)]
                            (cond
                              (not (true? admitted)) admitted
                              (and (not (.isInterrupted (Thread/currentThread)))
                                   (:readiness/write? (service/readiness svc))
                                   (not (.isInterrupted (Thread/currentThread))))
                              (reconcile-control! svc scope run-id control-id)
                              :else refused))
                          refused)})
    (service/recover-admitted-run! svc scope run-id authorize!)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} invalid [settings]
  (when-not (m/validate Settings settings)
    (anomaly/sub-anomaly :invalid-input :anomalies.job-service-http/invalid-recovery
                         (response/t :config/invalid-recovery) {})))

(defn- ^{:stratum 1} recovery-pass! [svc cursor {:keys [read-page! reconcile-control! report! page-size] :as settings}]
  (try
    (when (ready? svc)
      (let [{:keys [candidates next-cursor] :as page} (read-page! @cursor page-size)]
        (when (and (vector? candidates) (<= (count candidates) page-size) (m/validate Page page)
                   (or reconcile-control! (not-any? :control-id candidates)))
          (loop [pending (seq candidates)]
            (if (nil? pending)
              (when-not (.isInterrupted (Thread/currentThread))
                (reset! cursor next-cursor))
              (when (ready? svc)
                (let [answer (reconcile-candidate! svc settings (first pending))]
                  (diagnostics/report-result! report! answer)
                  (when-not (= :not-write-ready (get-in answer [:recovery/result :anomaly/data :job-service/error]))
                    (recur (next pending))))))))))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)))
    (catch Exception e
      (binding [*out* *err*]
        (println (log-message :recovery/pass-failed {:exception-class (.getName (class e))}))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [svc settings]
  (let [pool (scheduler)
        cursor (atom nil)
        interval (long (:interval-ms settings))]
    (.scheduleWithFixedDelay pool ^Runnable #(recovery-pass! svc cursor settings) interval interval TimeUnit/MILLISECONDS)
    #(stop! pool (:shutdown-wait-ms settings))))

(comment
  (invalid {}))
