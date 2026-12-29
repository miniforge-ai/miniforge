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
(ns ai.miniforge.subprocess.handles
  "Signalling processes by their handles and waiting, for a bounded time,
   until they exited."
  (:require
   [ai.miniforge.subprocess.pid-guard :as pid-guard])
  (:import
   (java.lang ProcessHandle)
   (java.util.concurrent ExecutionException TimeUnit TimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nanos-per-ms 1000000)

(defn ^{:stratum 0} signal!
  "Send each live handle in `handles` SIGTERM, or SIGKILL when `force?`,
   skipping any whose pid is 1 or this JVM's (`pid-guard/signalable?`).
   The JDK checks the handle's start time before it signals (see
   `termination`)."
  [force? handles]
  (doseq [^ProcessHandle handle handles
          :when (and (pid-guard/signalable? (.pid handle)) (.isAlive handle))]
    (if force? (.destroyForcibly handle) (.destroy handle))))

(defn ^{:stratum 0} exit-slice
  "Wait up to `left-ns` for the process of `handle`: true once it exited,
   false when it has not or is this JVM, `::interrupted` when the wait was."
  [^ProcessHandle handle left-ns]
  (try
    ;; The JDK refuses to wait for this JVM, and throws. A stop reaches here
    ;; with this JVM's handle when the process it stops started this JVM.
    (and (not= (.pid handle) (.pid (ProcessHandle/current)))
         (do (.get (.onExit handle) (max 0 left-ns) TimeUnit/NANOSECONDS) true))
    (catch TimeoutException _ false)
    (catch ExecutionException _ (not (.isAlive handle)))
    (catch InterruptedException _ ::interrupted)))

(defn ^{:stratum 0} until-deadline!
  "Run `slice` with the time left before `until` until it answers. An
   interrupt is recorded in `interrupted` and the wait resumes for the time
   left, so it never shortens the wait."
  [slice until interrupted]
  (loop []
    (let [outcome (slice (- until (System/nanoTime)))]
      (if (= ::interrupted outcome)
        (do (vreset! interrupted true) (recur))
        outcome))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} awaited!
  "Wait up to `ms`, one deadline for all, for each of `handles` to exit."
  [handles ms interrupted]
  (let [until (+ (System/nanoTime) (* ms nanos-per-ms))]
    (doseq [handle handles]
      (until-deadline! (partial exit-slice handle) until interrupted))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop!
  "Send each of `handles` SIGTERM, and SIGKILL to what is left after up to
   `grace-ms`; wait up to `grace-ms` more. Returns whether none is alive.
   `interrupted` is as in `until-deadline!`."
  [handles grace-ms interrupted]
  (signal! false handles)
  (awaited! handles grace-ms interrupted)
  (signal! true handles)
  (awaited! handles grace-ms interrupted)
  (not-any? #(.isAlive ^ProcessHandle %) handles))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (stop! [] 1000 (volatile! false)))
