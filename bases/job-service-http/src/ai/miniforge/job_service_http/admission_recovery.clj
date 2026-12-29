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
   [ai.miniforge.job-service-http.recovery-candidate :as candidate]
   [ai.miniforge.job-service-http.response :as response]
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
                          [:control-id {:optional true} :uuid]
                          [:running? {:optional true} [:= true]]]]]
   [:next-cursor [:maybe :string]]])

(defn- ^{:stratum 0} stop! [^ScheduledThreadPoolExecutor pool wait-ms]
  (.shutdownNow pool)
  (try
    (.awaitTermination pool wait-ms TimeUnit/MILLISECONDS)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      false)))

(defn- ^{:stratum 0} advance-page! [svc cursor settings {:keys [candidates next-cursor]}]
  (loop [pending (seq candidates)]
    (cond
      (.isInterrupted (Thread/currentThread)) nil
      (nil? pending) (reset! cursor next-cursor)
      (and (candidate/ready? svc)
           (candidate/reconcile-and-report! svc settings (first pending)))
      (recur (next pending)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} invalid [settings]
  (when-not (m/validate Settings settings)
    (anomaly/sub-anomaly :invalid-input :anomalies.job-service-http/invalid-recovery
                         (response/t :config/invalid-recovery) {})))

(defn- ^{:stratum 1} recovery-pass! [svc cursor {:keys [read-page! reconcile-control! page-size] :as settings}]
  (try
    (when (candidate/ready? svc)
      (let [{:keys [candidates] :as page} (read-page! @cursor page-size)]
        (when (and (vector? candidates) (<= (count candidates) page-size) (m/validate Page page)
                   (or reconcile-control! (not-any? :control-id candidates))
                   (not-any? #(and (:control-id %) (:running? %)) candidates))
          (advance-page! svc cursor settings page))))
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
