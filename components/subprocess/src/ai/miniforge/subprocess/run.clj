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
   [ai.miniforge.subprocess.recorded :as recorded]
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

(def ^{:stratum 0} ^:private held-prefix
  "Before a command's argv: a shell that waits for one line on its stdin and
   then becomes the command, which keeps the shell's pid and start time. The
   end of its stdin, which the death of this JVM is too, ends the shell
   without running the command."
  ["/bin/sh" "-c" "read -r _ && exec \"$0\" \"$@\" < /dev/null"])

(defn- ^{:stratum 0} started
  "Start `argv` in `dir` (nil: this process's directory), or nil when it
   cannot start (no such program, no such directory). With `env`, a map,
   the process's environment is that map alone, each key by `name` and
   each value by `str`, as clojure.java.shell's :env gives it; with nil,
   this process's."
  ^Process [argv dir env]
  (try
    (let [^ProcessBuilder builder (cond-> (ProcessBuilder. ^List (mapv str argv))
                                    dir (.directory (File. (str dir))))]
      (when env
        (doto (.environment builder)
          (.clear)
          (.putAll (update-vals (update-keys env name) str))))
      (.start builder))
    (catch IOException _ nil)))

(defn- ^{:stratum 0} close-stdin!
  "Write `text` to the stdin of `process` and close it: a command that reads
   input sees end-of-file instead of waiting out the deadline. A process
   that is gone already cannot be written to, and its exit says the rest."
  [^Process process ^String text]
  (try
    (with-open [stdin (.getOutputStream process)]
      (.write stdin (.getBytes text)))
    (catch IOException _ nil)))

(defn- ^{:stratum 0} texts
  "Each stream's kept text, ending in a note when it was cut."
  [[out err]]
  {:out (capture/drained-text out)
   :err (capture/drained-text err)})

(defn- ^{:stratum 0} unreleased
  "Why a held command may not run once its `record!` answered `answer`, or
   nil when it may: :not-recorded unless the answer is true, :interrupted
   when the calling thread is, :timed-out once `deadline` has passed."
  [answer deadline]
  (cond
    (not (true? answer))                        :not-recorded
    (.isInterrupted (Thread/currentThread))     :interrupted
    (not (pos? (- deadline (System/nanoTime)))) :timed-out))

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
  (let [stopped? (or (= :exited ended) (force stop))]
    (when-not (= :exited ended)
      (capture/await-drains! drains grace-ms)
      (run! capture/cancel-poll! drains))
    (when (= :interrupted ended)
      (.interrupt (Thread/currentThread)))
    (cond-> (assoc (texts drains) :outcome ended)
      (= :exited ended) (assoc :exit (.exitValue process))
      (not stopped?)    (assoc :left-running? true))))

(defn- ^{:stratum 1} release!
  "Let the held `process` run its command once `(record! recorded)` returned
   true, where `recorded` is what `stop-recorded!` takes, and return nil.
   `record!` runs on the calling thread, and `deadline` does not cut it
   short. When it answered anything else or threw, or answered after
   `deadline` or once the calling thread was interrupted, stop the process
   before its command runs. Then return the outcome (`unreleased`), with
   nothing read, and `:left-running? true` when the stop did not end the
   process. Without `record!` the process is not held."
  [process record! grace-ms deadline]
  (if (nil? record!)
    (do (close-stdin! process "")
        nil)
    (let [ended (volatile! :not-recorded)
          left? (volatile! false)]
      (try
        (vreset! ended (unreleased (record! (recorded/recorded process)) deadline))
        (finally
          (if @ended
            (vreset! left? (not (termination/stop-tree! process grace-ms)))
            (close-stdin! process "\n"))))
      (when-let [ended @ended]
        (cond-> {:outcome ended}
          (not= :not-recorded ended) (assoc :out "" :err "")
          @left?                     (assoc :left-running? true))))))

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
   `:timed-out`. `:left-running? true` beside an outcome says that the
   stop did not end the whole tree. A command that cannot start returns
   `{:outcome :not-started}`.

   With `:record!`, see the interface, a shell holds the command until that
   returned true, and `{:outcome :not-recorded}` is the answer when it did
   not (`release!`)."
  [argv {:keys [dir env timeout-ms max-bytes grace-ms record!]}]
  ;; The deadline comes first: a call without :timeout-ms throws before
  ;; there is a process to leave running.
  (let [deadline (+ (System/nanoTime) (* nanos-per-ms timeout-ms))
        grace-ms (or grace-ms default-grace-ms)
        process  (started (cond->> argv record! (into held-prefix)) dir env)]
    (if (nil? process)
      {:outcome :not-started}
      (or
       (release! process record! grace-ms deadline)
       (let [stop    (delay (termination/stop-tree! process grace-ms))
             limits  (cond-> {:on-overflow #(force stop)}
                       max-bytes (assoc :max-bytes max-bytes))
             exited? #(not (.isAlive process))
             drains  [(capture/drain-until-exit (.getInputStream process) exited? limits)
                      (capture/drain-until-exit (.getErrorStream process) exited? limits)]]
         (outcome process drains stop grace-ms (ending process drains deadline)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (run-bounded ["sh" "-c" "echo out; echo err >&2; exit 3"] {:dir "." :timeout-ms 5000})
  (run-bounded ["sleep" "60"] {:dir "." :timeout-ms 200})
  :leave-this-here)
