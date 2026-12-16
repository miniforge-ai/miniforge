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
(ns ai.miniforge.agent-environment.lifecycle.model-observation
  "Deadline-bound observation for hosted model readiness."
  (:require
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.refusal :as refusal])
  (:import [java.time Duration Instant]
           [java.util.concurrent Callable FutureTask SynchronousQueue ThreadFactory ThreadPoolExecutor TimeUnit TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-observe-ms 5000)

(defn ^{:stratum 0} worker-pool [parallelism]
  (ThreadPoolExecutor. 0 (int parallelism) 30 TimeUnit/SECONDS (SynchronousQueue.)
                        (reify ThreadFactory
                          (newThread [_ task]
                            (doto (Thread. task "miniforge-model-observation")
                              (.setDaemon true))))))

(defn- ^{:stratum 0} submit! [^ThreadPoolExecutor executor ^FutureTask read!]
  (try
    (.execute executor read!)
    true
    (catch RuntimeException e
      (if (= "java.util.concurrent.RejectedExecutionException" (.getName (class e)))
        false
        (throw e)))))

;------------------------------------------------------------------------------ Layer 1

(defonce ^{:stratum 1 :private true} worker-executor (worker-pool 16))

(defn- ^{:stratum 1} observe-within [executor provider target timeout-ms]
  ;; The read-only observer may still be cleaning up after the caller's
  ;; deadline. Its worker remains unavailable until it actually exits.
  (let [read! (FutureTask. ^Callable (bound-fn [] (protocol/observe-model-target provider target timeout-ms)))]
    (if (submit! executor read!)
      (try
        (.get read! timeout-ms TimeUnit/MILLISECONDS)
        (catch TimeoutException _
          (refusal/reason-anomaly :anomalies.agent-environment/observe-timeout {:timeout-ms timeout-ms}))
        (catch InterruptedException _
          (.interrupt (Thread/currentThread))
          (refusal/reason-anomaly :anomalies.agent-environment/observe-interrupted {}))
        (finally (.cancel read! true)))
      (refusal/reason-anomaly :anomalies.agent-environment/observe-overloaded {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe
  ([provider target now deadline]
   (observe worker-executor provider target now deadline))
  ([executor provider target ^Instant now ^Instant deadline]
   (let [timeout-ms (min max-observe-ms (.toMillis (Duration/between now deadline)))]
     (cond
       (not (pos? timeout-ms))
       (refusal/reason-anomaly :anomalies.agent-environment/observe-timeout {:timeout-ms 0})
       (not (satisfies? protocol/ModelObservationProvider provider))
       (refusal/reason-anomaly :anomalies.agent-environment/readiness-unsupported {})
       :else (observe-within executor provider target timeout-ms)))))

(comment ::hosted-model-readiness)
