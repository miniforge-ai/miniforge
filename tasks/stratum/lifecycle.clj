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
(ns stratum.lifecycle
  "Bound each connection and reap tool descendants before the next accept."
  (:require [babashka.process :as p]
            [stratum.policy :as policy])
  (:import [java.lang ProcessHandle]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reap-descendants! [^Process proc]
  (with-open [stream (.descendants proc)]
    (let [children (vec (iterator-seq (.iterator stream)))
          {:stratum/keys [reap-grace-ms reap-timeout-ms]} @policy/settings]
      (doseq [^ProcessHandle handle (rseq children)] (.destroyForcibly handle))
      ;; Give the parent time to collect children before killing it.
      (when (seq children) (.waitFor proc reap-grace-ms TimeUnit/MILLISECONDS))
      (doseq [^ProcessHandle handle children :when (.isAlive handle)]
        (.get (.onExit handle) reap-timeout-ms TimeUnit/MILLISECONDS)))))

(defn- ^{:stratum 0} join! [^Thread worker]
  ;; The connection deadline can race server shutdown.
  (let [interrupted (volatile! (Thread/interrupted))]
    (while (.isAlive worker)
      (try (.join worker) (catch InterruptedException _ (vreset! interrupted true))))
    (when @interrupted (.interrupt (Thread/currentThread)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stop! [^Process proc]
  (let [interrupted (Thread/interrupted)]
    (try
      (reap-descendants! proc)
      (finally
        (.destroyForcibly proc)
        (.waitFor proc)
        (when interrupted (.interrupt (Thread/currentThread)))))))

(defn ^{:stratum 1} with-worker! [task wait!]
  (let [worker (Thread. ^Runnable (bound-fn [] (try (task) (catch Exception _ nil))))]
    (.start worker)
    (try
      (wait! worker)
      (finally
        (.interrupt worker)
        (join! worker)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [opts command]
  (let [child (apply p/process opts command)
        ^Process proc (:proc child)]
    (try @child (finally (when (.isAlive proc) (stop! proc))))))

(defn ^{:stratum 2} within! [timeout-ms task]
  (with-worker! task #(.join ^Thread % (long timeout-ms))))
