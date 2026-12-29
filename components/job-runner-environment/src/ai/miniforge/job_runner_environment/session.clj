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
(ns ai.miniforge.job-runner-environment.session
  "Supervise a native session while trusted workflow code evaluates it."
  (:require
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly])
  (:import [java.util.concurrent ScheduledThreadPoolExecutor ThreadFactory TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scheduler []
  (ScheduledThreadPoolExecutor.
   1 (reify ThreadFactory
       (newThread [_ task]
         (doto (Thread. ^Runnable task "hosted-credential-renewal") (.setDaemon true))))))

(defn ^{:stratum 0} renew!
  "Attempt renewal without replacing an acknowledged session or workflow result."
  [renew-credential!]
  (try
    (renew-credential!)
    (catch InterruptedException _ (.interrupt (Thread/currentThread)))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} stop-renewals! [pool]
  (.shutdown ^ScheduledThreadPoolExecutor pool)
  (try
    (when-not (.awaitTermination ^ScheduledThreadPoolExecutor pool 1000 TimeUnit/MILLISECONDS)
      (.shutdownNow ^ScheduledThreadPoolExecutor pool))
    (catch InterruptedException _
      (.shutdownNow ^ScheduledThreadPoolExecutor pool)
      (.interrupt (Thread/currentThread)))))

(defn- ^{:stratum 0} native-status [{:keys [acting spend-grant config prompt]} started]
  (let [wc (:worker-controller started)
        initial (:session started)
        observed (worker/inspect wc acting initial)
        current (if (= :anomalies.agent-worker/unknown-session (anomaly/subtype observed))
                  (anomaly/let-ok [latest (worker/start! wc acting spend-grant (:lease started)
                                                         {:submission/binding (:session/binding initial)
                                                          :submission/config config :submission/prompt prompt})]
                    (worker/inspect wc acting latest))
                  observed)]
    current))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute! [{:keys [credential-ttl-seconds run-placed! recover-plan!]} plan started workflow run-id inputs]
  (let [pool (scheduler)
        interval (max 1 (quot (* 1000 credential-ttl-seconds) 3))]
    (try
      (renew! (:renew-credential! started))
      (.scheduleWithFixedDelay pool ^Runnable #(renew! (:renew-credential! started))
                               interval interval TimeUnit/MILLISECONDS)
      (let [answer (run-placed! workflow run-id inputs started)]
        (if (= :completed answer)
          (let [status (native-status plan started)]
            (cond
              (= :state/completed (:status/state status)) :completed
              (and recover-plan! (or (nil? status) (anomaly/anomaly? status)
                                     (#{:state/unknown :state/running} (:status/state status)))) :pending
              :else :failed))
          answer))
      (finally (stop-renewals! pool)))))

(comment (scheduler))
