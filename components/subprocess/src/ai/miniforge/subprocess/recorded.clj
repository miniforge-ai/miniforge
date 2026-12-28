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
(ns ai.miniforge.subprocess.recorded
  "Processes that a caller writes down, so that another JVM can stop them
   after its own died. A pid alone does not name a process for long: the
   system gives it to another one later. A pid and a start time do."
  (:require
   [ai.miniforge.subprocess.config :as config]
   [ai.miniforge.subprocess.handles :as handles])
  (:import
   (java.lang ProcessHandle)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} start-of
  "When the process of `handle` started, or nil when the system does not
   say."
  [^ProcessHandle handle]
  (.orElse (.startInstant (.info handle)) nil))

(defn- ^{:stratum 0} live-handle
  "A handle for the live process with `pid`, or nil when there is none."
  [pid]
  (when-let [^ProcessHandle handle (.orElse (ProcessHandle/of pid) nil)]
    (when (.isAlive handle)
      handle)))

(defn- ^{:stratum 0} tree
  "The handles of the process of `handle` and of every process it started,
   which are listed only while it lives; it comes last."
  [^ProcessHandle handle]
  (conj (vec (rseq (vec (.toArray (.descendants handle))))) handle))

(defn ^{:stratum 0} same-start?
  "Whether `recorded` and `now`, two start times read for one pid, are of
   one process. Each is an Instant or a Date, as EDN reads `#inst`. On
   Linux the JDK reads a start time as the boot time in whole seconds plus
   a tick count, and a corrected clock moves that boot time, so two JVMs
   may read times that differ a little. A pid is not given away again as
   fast as that."
  [recorded now]
  (<= (abs (- (inst-ms recorded) (inst-ms now))) config/ownership-margin-ms))

(defn ^{:stratum 0} refusal
  "Why the process that was recorded as `pid` and `start` may not be looked
   for, or nil. A pid below 2 names no child of anybody here, and `own-pid`
   is this process."
  [{:keys [pid start]} own-pid]
  (cond
    (not (and (int? pid) (< 1 pid))) :not-a-child
    (= pid own-pid)                  :own-process
    (not (inst? start))              :start-unknown))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} recorded
  "{:pid :start} of `process`, for `stop-recorded!`."
  [^Process process]
  {:pid (.pid process) :start (start-of (.toHandle process))})

(defn- ^{:stratum 1} stop-live!
  "Stop the process of `handle` with all it started; an interrupt stays set."
  [handle grace-ms]
  (let [interrupted (volatile! (Thread/interrupted))]
    (try
      {:stopped? (handles/stop! (tree handle) grace-ms interrupted)}
      (finally
        (when @interrupted (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop-recorded!
  "Stop the process that `recorded` names, if it still runs, with every
   process it started; see the interface."
  [{:keys [pid start] :as recorded} grace-ms]
  (let [refused (refusal recorded (.pid (ProcessHandle/current)))
        handle  (when-not refused (live-handle pid))
        now     (some-> handle start-of)]
    (cond
      refused                       {:stopped? false :refused refused}
      (nil? handle)                 {:stopped? true}
      (nil? now)                    {:stopped? false :refused :start-unknown}
      (not (same-start? start now)) {:stopped? true}
      :else                         (stop-live! handle grace-ms))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refusal {:pid 1 :start (Instant/now)} 100)
  :leave-this-here)
