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
(ns ai.miniforge.subprocess.termination
  "Stopping a child process together with every process it started:
   politely first, then by force, each with a bounded wait."
  (:import
   (java.lang ProcessHandle)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nanos-per-ms 1000000)

(defn- ^{:stratum 0} descendants-of
  "The processes `process` started, leaf first, listed while it is alive:
   once it dies they are re-parented and drop out of the list. A Process
   with no native handle (a test proxy) has none."
  [^Process process]
  (try
    (vec (rseq (vec (.toArray (.descendants process)))))
    (catch UnsupportedOperationException _ [])))

(defn- ^{:stratum 0} signal!
  "Send every live descendant, then `process`, SIGTERM, or SIGKILL when `force?`."
  [force? ^Process process descendants]
  (doseq [^ProcessHandle handle descendants :when (.isAlive handle)]
    (if force? (.destroyForcibly handle) (.destroy handle)))
  (if force? (.destroyForcibly process) (.destroy process)))

(defn- ^{:stratum 0} wait-slice
  [^Process process left-ns]
  (try
    (.waitFor process (max 0 left-ns) TimeUnit/NANOSECONDS)
    (catch InterruptedException _ ::interrupted)))

(defn- ^{:stratum 0} gone?
  [^Process process descendants]
  (and (not (.isAlive process)) (not-any? #(.isAlive ^ProcessHandle %) descendants)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} waited!
  "Wait up to `ms` for `process` to exit. An interrupt is recorded in
   `interrupted` and the wait resumes for the time left, so it never
   shortens the wait."
  [process ms interrupted]
  (let [until (+ (System/nanoTime) (* ms nanos-per-ms))]
    (loop []
      (let [outcome (wait-slice process (- until (System/nanoTime)))]
        (if (= ::interrupted outcome)
          (do (vreset! interrupted true) (recur))
          outcome)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop-tree!
  [^Process process grace-ms]
  (let [descendants (descendants-of process)
        interrupted (volatile! (Thread/interrupted))]
    (try
      (signal! false process descendants)
      (waited! process grace-ms interrupted)
      (signal! true process descendants)
      (waited! process grace-ms interrupted)
      (gone? process descendants)
      (finally (when @interrupted (.interrupt (Thread/currentThread)))))))
