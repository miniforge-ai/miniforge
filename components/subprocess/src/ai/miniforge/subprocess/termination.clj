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
   child and all of its listed descendants. Once a child that led a
   process group of its own has exited, its descendants are no longer
   listed; `stop-group!` stops the members of that group instead.

   Every signal goes through a ProcessHandle, never `kill` with a group
   id. A handle keeps the start time the JDK read when it was made, and
   where the OS reports one the JDK signals only a process with that
   start time: a process that exited and whose pid was reused since is
   not signalled.

   The catches here are plain `try`: this component has no slingshot
   dependency (rule 211's first exemption)."
  (:require
   [ai.miniforge.subprocess.config :as config]
   [clojure.string :as str])
  (:import
   (java.io File)
   (java.lang ProcessBuilder$Redirect ProcessHandle)
   (java.time Instant)
   (java.util.concurrent ExecutionException TimeUnit TimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nanos-per-ms 1000000)

(def ^{:stratum 0} listing-timeout-ms
  "How long `process-groups` waits for ps."
  10000)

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

(defn- ^{:stratum 0} signal-handles!
  "Send each live handle in `handles` SIGTERM, or SIGKILL when `force?`.
   The JDK checks the handle's start time before it signals (see the
   namespace doc)."
  [force? handles]
  (doseq [^ProcessHandle handle handles :when (.isAlive handle)]
    (if force? (.destroyForcibly handle) (.destroy handle))))

(defn ^{:stratum 0} group-leader
  "The pid and start time of `process`, read once it has started:
   `stop-group!` stops the group it leads only while that pid is not
   another process's. Nil for a Process with no native handle."
  [^Process process]
  (try
    (let [handle (.toHandle process)]
      {:pid   (.pid handle)
       :start (.orElse (.startInstant (.info handle)) nil)})
    (catch UnsupportedOperationException _ nil)))

(defn ^{:stratum 0} process-state
  "The start time of the live process with `pid` now, as {:start}, or nil
   when there is none."
  [pid]
  (when-let [^ProcessHandle handle (.orElse (ProcessHandle/of pid) nil)]
    (when (.isAlive handle)
      {:start (.orElse (.startInstant (.info handle)) nil)})))

(defn ^{:stratum 0} process-groups
  "Each process's group id by pid, from `ps -A -o pid= -o pgid=`; nil
   when ps fails or does not finish within `timeout-ms`. The output goes
   to a temp file in `dir` (nil: the JVM's temp directory), so the wait
   is bounded whatever ps does; a temp file that cannot be made gives nil
   too. An interrupt gives nil and is set again."
  [^File dir timeout-ms]
  (try
    (let [out (File/createTempFile "ps-groups" ".txt" dir)]
      (try
        (let [p (.start (doto (ProcessBuilder. ^java.util.List ["ps" "-A" "-o" "pid=" "-o" "pgid="])
                          (.redirectOutput out)
                          (.redirectError ProcessBuilder$Redirect/DISCARD)))]
          (if (and (.waitFor p timeout-ms TimeUnit/MILLISECONDS) (zero? (.exitValue p)))
            (into {}
                  (keep #(let [[pid pgid] (str/split (str/trim %) #"\s+")]
                           (when (and pid pgid) [(parse-long pid) (parse-long pgid)])))
                  (str/split-lines (slurp out)))
            (do (.destroyForcibly p) nil)))
        (finally (.delete out))))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      nil)
    (catch java.io.IOException _ nil)))

(defn ^{:stratum 0} group-refusal
  "Why the group `leader` (`group-leader`) led may not be stopped, or nil
   when it may. `groups` is a `process-groups` listing, `own-pid` this
   process's pid, and `now` the `process-state` of the leader's pid now.
   Refused: no leader; a listing that is missing or lacks this process;
   a group id not above 1; this process, or this process's group; a
   leader whose start time is unknown (it exited before it was read);
   and a leader pid that is live now, which is either the leader, not
   yet exited, or another process that took its pid. The OS does not give a new process a pid that is
   still a group's id, so while the exited leader's group has members,
   no other process has its pid."
  [leader groups own-pid now]
  (let [pid (:pid leader)]
    (cond
      (nil? leader)                 :no-leader
      (not (and pid (< 1 pid)))     :not-a-group
      (= pid own-pid)               :own-process
      (nil? (get groups own-pid))   :unlisted
      (= pid (get groups own-pid))  :own-group
      (nil? (:start leader))        :leader-unknown
      (and now (not= (:start now) (:start leader))) :leader-pid-reused
      now                           :leader-alive)))

(defn ^{:stratum 0} group-members
  "The pids `groups` lists in group `leader-pid`, without pid 1 and
   `own-pid`, sorted."
  [groups leader-pid own-pid]
  (sort (keep (fn [[pid pgid]]
                (when (and (= pgid leader-pid) (< 1 pid) (not= pid own-pid)) pid))
              groups)))

(defn ^{:stratum 0} member-handles
  "A handle for each live pid in `pids`, made now, while the listing is
   fresh: the handle, not the pid, is what gets signalled, and the JDK
   checks its start time first."
  [pids]
  (into [] (keep #(.orElse (ProcessHandle/of %) nil)) pids))

(defn ^{:stratum 0} ownership-shown?
  "True when one of `members`, handles for the processes listed in the
   group an exited leader led, started at least `margin-ms` before
   `exited`, the instant that leader's exit was seen. The group's id only
   becomes free once every process holding it as group or session id has
   exited, which is after the leader's exit, so a process that took the
   id since started after it: a member that started before the exit is
   the leader's, the id was never freed, and so every member is the
   leader's. The margin is there because on Linux the JDK reads a start
   time as the boot time in whole seconds plus the start tick, which can
   be off by up to about 1 s: a process that took the id just after the
   exit could read as started before it. A member that started within the
   margin does not count, which can refuse a stop of the leader's own
   members and leave them running; neither does a member with no start
   time, and nil `exited` shows nothing."
  [members ^Instant exited margin-ms]
  (boolean
   (and exited
        (let [cutoff (.minusMillis exited (long margin-ms))]
          (some (fn [^ProcessHandle handle]
                  (when-let [^Instant start (.orElse (.startInstant (.info handle)) nil)]
                    (not (.isAfter start cutoff))))
                members)))))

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

(defn- ^{:stratum 1} signal!
  "Send every live descendant, then the process, SIGTERM, or SIGKILL when
   `force?`. The process is signalled through its handle, never
   `Process.destroy`: that also closes the process's stdin, which blocks
   while another thread is stuck writing to a child that does not read, so
   a child ignoring SIGTERM would never get SIGKILL. Only a Process with no
   handle is signalled directly."
  [force? ^Process process descendants root]
  (signal-handles! force? (cond-> descendants root (conj root)))
  (when-not root
    (if force? (.destroyForcibly process) (.destroy process))))

(defn- ^{:stratum 1} handles-awaited!
  "Wait up to `ms`, one deadline for all, for each of `handles` to exit."
  [handles ms interrupted]
  (let [until (+ (System/nanoTime) (* ms nanos-per-ms))]
    (doseq [handle handles]
      (until-deadline! (partial handle-slice handle) until interrupted))))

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

(defn ^{:stratum 2} stop-group!
  "Stop the members of the process group `leader` (`group-leader`) led,
   once the leader has exited: its descendants are no longer listed then,
   but those that stayed in its group still carry its pid as their group
   id. Returns {:stopped? :members}, or {:stopped? false :refused reason}
   (`group-refusal`) with nothing signalled.

   The leader pid is looked up only when it is above 1. The members are
   listed with ps, and a handle is made for each at once
   (`member-handles`). ps lists the groups again: a second listing that
   is missing or lacks this process is refused as the first one is, and
   only the handles whose pid it still lists in the group are kept. A
   handle made for a pid that left the group and was reused between the
   first listing and the handle is dropped; one whose process exits and
   whose pid is reused after that is not signalled, since the JDK
   compares the handle's start time. Pid 1 and this process are never
   members. Each member gets SIGTERM, then SIGKILL after up to
   `grace-ms`, as in `stop-tree!`. A process that started a session or
   group of its own is not a member.

   `leader` carries :exited, the instant its exit was seen, recorded
   before any listing. Members are signalled only when one of them
   started at least `config/ownership-margin-ms` before it
   (`ownership-shown?`); otherwise the stop is refused as
   :ownership-unknown and they keep running. If the group
   emptied and another process took its id, the members listed would be
   that process's. Refusing can leave the leader's own processes running;
   that is chosen over signalling processes not shown to be its. A group
   with no members is {:stopped? true :members 0}."
  [leader grace-ms]
  (let [interrupted (volatile! (Thread/interrupted))]
    (try
      (let [own-pid (.pid (ProcessHandle/current))
            pid     (:pid leader)
            groups  (process-groups nil listing-timeout-ms)
            now     (when (and (integer? pid) (< 1 pid)) (process-state pid))
            refusal (group-refusal leader groups own-pid now)
            handles (when-not refusal
                      (member-handles (group-members groups pid own-pid)))
            again   (when-not refusal (process-groups nil listing-timeout-ms))
            members (filterv #(= pid (get again (.pid ^ProcessHandle %))) handles)]
        (cond
          refusal                     {:stopped? false :refused refusal}
          (nil? (get again own-pid))  {:stopped? false :refused :unlisted}
          (and (seq members)
               (not (ownership-shown? members (:exited leader) config/ownership-margin-ms)))
          {:stopped? false :refused :ownership-unknown}
          :else
          (do (signal-handles! false members)
              (handles-awaited! members grace-ms interrupted)
              (signal-handles! true members)
              (handles-awaited! members grace-ms interrupted)
              {:stopped? (not-any? #(.isAlive ^ProcessHandle %) members)
               :members  (count members)})))
      (finally (when @interrupted (.interrupt (Thread/currentThread)))))))
