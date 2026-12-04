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
   politely first, then by force, each phase with a bounded wait for the
   child and all of its listed descendants."
  (:import
   (java.lang ProcessHandle)
   (java.util.concurrent ExecutionException TimeUnit TimeoutException)))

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

(defn- ^{:stratum 0} root-handle
  "The process's own handle, or nil for a Process with no native handle."
  [^Process process]
  (try
    (.toHandle process)
    (catch UnsupportedOperationException _ nil)))

(defn- ^{:stratum 0} signal!
  "Send every live descendant, then the process, SIGTERM, or SIGKILL when
   `force?`. The process is signalled through its handle, never
   `Process.destroy`: that also closes the process's stdin, which blocks
   while another thread is stuck writing to a child that does not read, so
   a child ignoring SIGTERM would never get SIGKILL. Only a Process with no
   handle is signalled directly."
  [force? ^Process process descendants root]
  (doseq [^ProcessHandle handle (cond-> descendants root (conj root)) :when (.isAlive handle)]
    (if force? (.destroyForcibly handle) (.destroy handle)))
  (when-not root
    (if force? (.destroyForcibly process) (.destroy process))))

(defn- ^{:stratum 0} process-slice
  "Wait up to `left-ns` for `process`: true once it exited, false when it
   has not, `::interrupted` when the wait was."
  [^Process process left-ns]
  (try
    (.waitFor process (max 0 left-ns) TimeUnit/NANOSECONDS)
    (catch InterruptedException _ ::interrupted)))

(defn- ^{:stratum 0} handle-slice
  "Wait up to `left-ns` for a descendant: as `process-slice`."
  [^ProcessHandle handle left-ns]
  (try
    (.get (.onExit handle) (max 0 left-ns) TimeUnit/NANOSECONDS)
    true
    (catch TimeoutException _ false)
    (catch ExecutionException _ (not (.isAlive handle)))
    (catch InterruptedException _ ::interrupted)))

(defn- ^{:stratum 0} until-deadline!
  "Run `slice` with the time left before `until` until it answers. An
   interrupt is recorded in `interrupted` and the wait resumes for the time
   left, so it never shortens the wait."
  [slice until interrupted]
  (loop []
    (let [outcome (slice (- until (System/nanoTime)))]
      (if (= ::interrupted outcome)
        (do (vreset! interrupted true) (recur))
        outcome))))

(defn- ^{:stratum 0} gone?
  [^Process process descendants]
  (and (not (.isAlive process)) (not-any? #(.isAlive ^ProcessHandle %) descendants)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} awaited!
  "Wait up to `ms`, one deadline for all, for `process` and each descendant
   to exit."
  [process descendants ms interrupted]
  (let [until (+ (System/nanoTime) (* ms nanos-per-ms))]
    (until-deadline! (partial process-slice process) until interrupted)
    (doseq [handle descendants]
      (until-deadline! (partial handle-slice handle) until interrupted))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop-tree!
  [^Process process grace-ms]
  (let [descendants (descendants-of process)
        root (root-handle process)
        interrupted (volatile! (Thread/interrupted))]
    (try
      (signal! false process descendants root)
      (awaited! process descendants grace-ms interrupted)
      (signal! true process descendants root)
      (awaited! process descendants grace-ms interrupted)
      (gone? process descendants)
      (finally (when @interrupted (.interrupt (Thread/currentThread)))))))
