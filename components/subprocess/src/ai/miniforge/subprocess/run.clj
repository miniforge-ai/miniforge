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
(ns ai.miniforge.subprocess.run
  "Running one command to its end under a deadline over the whole call:
   until it exits and both output streams are read to what it wrote, each
   kept to a byte limit. A call that ends any other way has its process tree
   stopped. The outcome is data for the caller to translate.

   Plain `try`: this component has no slingshot dependency (rule 211
   exemption a)."
  (:require
   [ai.miniforge.subprocess.capture :as capture]
   [ai.miniforge.subprocess.termination :as termination])
  (:import
   (java.io File IOException)
   (java.util List)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nanos-per-ms
  "Nanoseconds in a millisecond: the deadline is kept on System/nanoTime."
  1000000)

(def ^{:stratum 0} default-grace-ms
  "How long a stopped tree gets per signal (SIGTERM, then SIGKILL) when the
   caller names none: long enough for a linter or test runner to flush and
   exit on SIGTERM, short enough that a hung one does not hold its caller."
  2000)

(defn- ^{:stratum 0} left-ns [deadline] (max 0 (- deadline (System/nanoTime))))

(defn- ^{:stratum 0} drained-within?
  "True when the drain reached end-of-stream within `ms`."
  [handle ms]
  (not= ::pending (deref (:future handle) ms ::pending)))

(defn- ^{:stratum 0} started
  "Start `argv` in `dir` (nil: this process's directory), or nil when it
   cannot start (no such program, no such directory). With `env`, a map,
   the process's environment is that map alone, each key by `name` and
   each value by `str`, as clojure.java.shell's :env gives it; with nil,
   this process's. Its stdin is closed at once: a command that reads input
   sees end-of-file instead of waiting out the deadline."
  ^Process [argv dir env]
  (try
    (let [^ProcessBuilder builder (cond-> (ProcessBuilder. ^List (mapv str argv))
                                    dir (.directory (File. (str dir))))]
      (when env
        (doto (.environment builder)
          (.clear)
          (.putAll (update-vals (update-keys env name) str))))
      (let [process (.start builder)]
        (.close (.getOutputStream process))
        process))
    (catch IOException _ nil)))

(defn- ^{:stratum 0} texts
  "Each stream's kept text, ending in a note when it was cut."
  [[out err]]
  {:out (capture/drained-text out)
   :err (capture/drained-text err)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ending
  "How the call ended by `deadline`. Decided after both waits, so a limit
   passed at any point reads as `:overflowed` (its drain began the stop);
   else `:exited` once the process exited and both streams were read to
   what it wrote, `:timed-out` when the process is still running or a
   stream still being read then, `:interrupted` when the calling thread
   was."
  [^Process process drains deadline]
  (try
    (let [exited?  (.waitFor process (left-ns deadline) TimeUnit/NANOSECONDS)
          drained? (and exited?
                        (every? #(drained-within? % (quot (left-ns deadline) nanos-per-ms)) drains))]
      (cond
        (some capture/overflowed? drains) :overflowed
        drained?                          :exited
        :else                             :timed-out))
    (catch InterruptedException _ :interrupted)))

(defn- ^{:stratum 1} outcome
  "The call's result for how it `ended`. Every ending but `:exited` forces
   `stop`, the one stop of the process tree the call shares with its
   drains, gives the drains `grace-ms` to read what the stopped tree left,
   then cancels them without waiting on their streams. A stop a drain
   began on passing its limit is waited out, not run again: once the
   process has died its descendants can no longer be listed, so a second
   stop would find nothing to signal while the first is still waiting on
   a descendant that ignores SIGTERM. An interrupt is set again on the
   calling thread, since catching it cleared the flag."
  [^Process process drains stop grace-ms ended]
  (when-not (= :exited ended)
    (force stop)
    (capture/await-drains! drains grace-ms)
    (run! capture/cancel-poll! drains))
  (when (= :interrupted ended)
    (.interrupt (Thread/currentThread)))
  (cond-> (assoc (texts drains) :outcome ended)
    (= :exited ended) (assoc :exit (.exitValue process))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-bounded
  "Run `argv` in `:dir` (default: this process's directory) to its end
   within `:timeout-ms` (required), keeping at most `:max-bytes` of each
   stream (default: the capture limit), with `:env` (a map) as its whole
   environment (default: this process's).

   Returns `{:outcome :exited :exit n :out s :err s}`, or `{:outcome o
   :out s :err s}` with what was read before `o` — `:timed-out`,
   `:overflowed` or `:interrupted` — having stopped the process tree with
   `:grace-ms` per signal and returned only once that stop ended. The tree is
   the process and the processes it started that are still its
   descendants (see `stop-tree!`): a worker left running after the process
   exited is no longer reachable. It does not hold the call either: what it
   writes once the JDK has closed the pipes at the exit is not read, and a
   stream the JDK still holds at the deadline ends the call as
   `:timed-out`. A command that cannot start returns
   `{:outcome :not-started}`."
  [argv {:keys [dir env timeout-ms max-bytes grace-ms]}]
  ;; The deadline comes first: a call without :timeout-ms throws before
  ;; there is a process to leave running.
  (let [deadline (+ (System/nanoTime) (* nanos-per-ms timeout-ms))
        grace-ms (or grace-ms default-grace-ms)]
    (if-let [process (started argv dir env)]
      (let [stop    (delay (termination/stop-tree! process grace-ms))
            limits  (cond-> {:on-overflow #(force stop)}
                      max-bytes (assoc :max-bytes max-bytes))
            exited? #(not (.isAlive process))
            drains  [(capture/drain-until-exit (.getInputStream process) exited? limits)
                     (capture/drain-until-exit (.getErrorStream process) exited? limits)]]
        (outcome process drains stop grace-ms (ending process drains deadline)))
      {:outcome :not-started})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (run-bounded ["sh" "-c" "echo out; echo err >&2; exit 3"] {:dir "." :timeout-ms 5000})
  (run-bounded ["sleep" "60"] {:dir "." :timeout-ms 200})
  :leave-this-here)
