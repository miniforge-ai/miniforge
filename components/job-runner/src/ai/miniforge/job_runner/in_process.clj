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
(ns ai.miniforge.job-runner.in-process
  "Bounded, in-process execution for trusted workflows. The state monitor serializes
   admission, worker take and shutdown. Workflow code and callbacks run outside it."
  (:require
   [ai.miniforge.job-runner.in-process-work :as work]
   [ai.miniforge.job-runner.interface.protocol :as protocol]
   [ai.miniforge.job-runner.refusal :as refusal]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.util.concurrent ExecutorService Executors LinkedBlockingQueue ThreadFactory ThreadPoolExecutor TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} worker-pool [concurrency capacity]
  (let [default-factory (Executors/defaultThreadFactory)
        factory (reify ThreadFactory
                  (newThread [_ task]
                    (doto (.newThread default-factory task)
                      (.setDaemon true))))]
    (ThreadPoolExecutor. (int concurrency) (int concurrency) 0 TimeUnit/MILLISECONDS
                         (LinkedBlockingQueue. (int capacity)) factory)))

(defn- ^{:stratum 0} take! [state run-id]
  (locking state
    (when (contains? (:queued @state) run-id)
      (swap! state #(-> % (update :queued disj run-id) (update :running conj run-id)))
      true)))

(defn- ^{:stratum 0} close! [state ^ThreadPoolExecutor executor]
  (locking state
    (when-not (:dropped @state)
      (swap! state #(assoc % :queued #{} :dropped (:queued %)))
      (.clear (.getQueue executor))
      (.shutdown executor))))

(defn- ^{:stratum 0} admit!
  [state ^ExecutorService executor capacity run-id ^Runnable task]
  (locking state
    (let [{:keys [dropped queued running]} @state]
      (cond
        dropped (refusal/refusal :unavailable :anomalies.job-runner/shut-down {})
        (or (contains? queued run-id) (contains? running run-id))
        (refusal/refusal :conflict :anomalies.job-runner/already-started {})
        (>= (+ (count queued) (count running)) capacity)
        (refusal/refusal :unavailable :anomalies.job-runner/queue-full {})
        :else
        (do
          (.execute executor task)
          (swap! state update :queued conj run-id)
          {:job-runner/run-id run-id})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-launch! [state driver {:launch/keys [run-id recovery-attempt] :as launch}]
  (when (take! state run-id)
    (try+
      (if-let [with-run! (:with-run! driver)]
        (with-run! run-id recovery-attempt #(work/run-claimed! driver launch))
        (work/run-claimed! driver launch))
      (finally
        (locking state
          (swap! state update :running disj run-id))))))

(defn- ^{:stratum 1} stop! [state ^ThreadPoolExecutor executor wait-ms]
  (close! state executor)
  (.awaitTermination executor (long wait-ms) TimeUnit/MILLISECONDS)
  (let [{:keys [dropped running]} @state]
    {:job-runner/dropped dropped :job-runner/unfinished running}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runner
  "Create a runner with validated EDN settings and injected workflow functions."
  [driver {:keys [concurrency capacity shutdown-wait-ms]}]
  (let [state (atom {:queued #{} :running #{}})
        executor (worker-pool concurrency capacity)]
    (reify protocol/JobRunner
      (start! [_ {:launch/keys [run-id] :as launch}]
        (if (and (seq (:launch/resources launch)) (nil? (:run-limited-workflow! driver)))
          (refusal/refusal :unsupported :anomalies.job-runner/unsupported-resource-limits {})
          (admit! state executor capacity run-id #(run-launch! state driver launch))))
      (shutdown! [_] (stop! state executor shutdown-wait-ms))
      protocol/RunningRecovery
      (recover! [_ {:launch/keys [run-id] :as launch}]
        (if (:recover-workflow! driver)
          (admit! state executor capacity run-id #(run-launch! state driver launch))
          (refusal/refusal :unsupported :anomalies.job-runner/unsupported-recovery {})))
      protocol/ResourceLimits
      (resource-limits? [_] (some? (:run-limited-workflow! driver)))
      protocol/WriteReadiness
      (write-ready? [_] (if-let [probe (:write-ready? driver)] (true? (probe)) true)))))

(comment
  (protocol/shutdown! (runner {} {:concurrency 1 :capacity 2 :shutdown-wait-ms 1000})))
