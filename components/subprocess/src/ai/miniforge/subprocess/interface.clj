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
(ns ai.miniforge.subprocess.interface
  "Bounded capture of a child process's stdout and stderr, so no stream a
   child writes can grow the JVM heap without limit, stopping a child
   with every process it started, and running one command to its end
   under a deadline with both."
  (:require
   [ai.miniforge.subprocess.capture :as capture]
   [ai.miniforge.subprocess.config :as config]
   [ai.miniforge.subprocess.recorded :as recorded]
   [ai.miniforge.subprocess.run :as run]
   [ai.miniforge.subprocess.termination :as termination]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-captured-bytes
  "Most bytes `drain-stream` keeps from one stream unless told otherwise:
   :subprocess/max-captured-bytes in config/subprocess/capture.edn."
  config/max-captured-bytes)

(def ^{:stratum 0} ownership-margin-ms
  "How long before an exited leader's :exited a member of its group must
   have started for `stop-group!` to treat the group as the leader's, and
   how far apart two start times of one pid may be for `stop-recorded!`:
   :subprocess/ownership-margin-ms in config/subprocess/termination.edn,
   1000 to 5000 ms."
  config/ownership-margin-ms)

(def ^{:stratum 0} output-limit-exit-code
  "Exit code for a child its caller stopped because a stream passed the
   capture limit. 141 is 128 + SIGPIPE, what a shell reports for a writer
   whose reader stopped reading."
  capture/output-limit-exit-code)

(defn ^{:stratum 0} drain-stream
  "Copy `stream` into a buffer on a background thread, keeping at most
   `:max-bytes` (default `max-captured-bytes`), and close it at end-of-stream.

   Bytes past the limit are read and discarded, so the child never blocks on
   a full pipe. The first time that happens the handle is marked overflowed
   and `:on-overflow`, a no-argument fn, runs on the drain thread; a caller
   that cannot use cut output passes one that stops the child.

   Returns a handle for `drained-text`, `drained-bytes`, `overflowed?` and
   `cancel-drain!`. Its `:future` completes at end-of-stream, or when the
   stream is closed under it (`cancel-drain!`, Process.destroy), keeping
   what was read; it does not fail on a closed stream."
  ([stream] (capture/drain-stream stream {}))
  ([stream opts] (capture/drain-stream stream opts)))

(defn ^{:stratum 0} read-bounded
  "`drain-stream` on the calling thread, for a caller that already reads on
   a thread of its own: read `stream` to its end with the same limit and
   `:on-overflow`, close it, and return the handle for `drained-text`,
   `drained-bytes`, `overflowed?` and `capture-limit`. The handle has no
   `:future`, so it is not for `cancel-drain!`."
  ([stream] (capture/read-bounded stream {}))
  ([stream opts] (capture/read-bounded stream opts)))

(defn ^{:stratum 0} drained-text
  "The kept bytes as UTF-8 text, ending in a note when the stream was cut,
   so a reader of the text can tell. Safe to call while the drain runs."
  [handle]
  (capture/drained-text handle))

(defn ^{:stratum 0} drained-bytes
  "The kept bytes. Safe to call while the drain still runs."
  ^bytes [handle]
  (capture/drained-bytes handle))

(defn ^{:stratum 0} overflowed?
  "True once the stream passed the handle's limit: the kept bytes are then
   only its head."
  [handle]
  (capture/overflowed? handle))

(defn ^{:stratum 0} capture-limit
  "The most bytes the handle keeps: its :max-bytes."
  [handle]
  (capture/capture-limit handle))

(defn ^{:stratum 0} cancel-drain!
  "Stop a drain that has not reached end-of-stream. A thread parked in a
   pipe read ignores interrupts, so the stream is closed first and the
   future cancelled after. A no-op on a finished drain."
  [handle]
  (capture/cancel-drain! handle))

(defn ^{:stratum 0} stop-tree!
  "Stop `process` and every process it started. Its descendants are listed
   first, while it lives. Each live one, leaf first, then the process, gets
   SIGTERM; after up to `grace-ms` for all of them to exit, every survivor
   gets SIGKILL and all get up to `grace-ms` more. Returns true when the
   process and the listed descendants are no longer alive. An interrupt on
   the calling thread never shortens a wait; it is kept and set again on
   return."
  [process grace-ms]
  (termination/stop-tree! process grace-ms))

(defn ^{:stratum 0} group-leader
  "The pid, start time and session id of `process`, a child started as
   the leader of a session of its own, read once it has started and
   while it runs; :session, its session id, is kept only when it is its
   pid, and is left out where ps gives no session ids, as on macOS. Nil
   for a Process with no native handle. `stop-group!` takes it."
  [process]
  (termination/group-leader process))

(defn ^{:stratum 0} stop-group!
  "Once the group leader `leader` (`group-leader`) has exited, stop the
   processes still in its group: SIGTERM, then SIGKILL after up to
   `grace-ms`, each through a ProcessHandle made when the group was
   listed, never `kill` with a group id. Refused, with nothing signalled,
   for a group id not above 1, this process or its group, a leader whose
   start time is unknown, and a leader pid that is live now (the leader
   itself or another process with its pid). Also refused, as
   :ownership-unknown, when no listed member started at least the
   configured margin (config/subprocess/termination.edn) before
   `leader`'s :exited, the instant its exit was seen, which the caller
   records before calling: the group's id may then have been freed and
   taken by another process. Refused as :session-mismatch when a member
   still alive is not in the leader's :session, and as :session-unknown when only one
   of :session and the session listing is there. Pid 1 and this process
   are never signalled. Returns {:stopped? :members} or {:stopped? false
   :refused reason}."
  [leader grace-ms]
  (termination/stop-group! leader grace-ms))

(defn ^{:stratum 0} stop-recorded!
  "Stop the process that `recorded`, {:pid :start}, names, as `:record!` of
   `run-bounded` was given it, perhaps in another JVM that has died since.
   :start is an Instant, or a Date as EDN reads it back.
   Each process it started that is still its descendant is stopped with it,
   as `stop-tree!` does with `grace-ms`. Returns {:stopped? true} when none
   of them is alive, also when that process had ended before or its pid is
   another process's now. Otherwise {:stopped? false}, with :refused and
   nothing signalled when the pid is below 2 (:not-a-child) or this
   process's (:own-process), or when its start time is not known
   (:start-unknown). A process that outlived the recorded one is out of
   reach."
  [recorded grace-ms]
  (recorded/stop-recorded! recorded grace-ms))

(defn ^{:stratum 0} run-bounded
  "Run `argv` in `:dir` (default: this process's directory) to its end
   within `:timeout-ms` (required), keeping at most `:max-bytes` of each
   stream (default `max-captured-bytes`), with `:env` (a map) as its whole
   environment (default: this process's).
   Returns `{:outcome :exited :exit n :out s :err s}`; `{:outcome o :out s
   :err s}` for `:timed-out`, `:overflowed` or `:interrupted`, each having
   stopped the process and its live descendants with `:grace-ms` per
   signal; or `{:outcome :not-started}` when the command cannot start.
   `:left-running? true` beside an outcome says that the stop did not end
   all of them.

   `:record!` is a function for a caller that must not lose sight of the
   process. It is given {:pid :start} of the process, for `stop-recorded!`,
   before the command runs. The command runs once it returned true, and
   never when it returned anything else (`{:outcome :not-recorded}`), when it
   threw, or when this JVM died meanwhile. Until then a shell, /bin/sh,
   holds the command and then becomes it, so one that is not there exits
   127. The shell has the command's `:env`: it looks for the command on the
   PATH there, and adds entries of its own, such as PWD. `:record!` runs on
   the calling thread, and `:timeout-ms` does not cut it short. When it
   returned true only after the deadline, or once the calling thread was
   interrupted, the command does not run either: the outcome is `:timed-out`
   or `:interrupted`, with empty :out and :err. When the command did not
   run, `:left-running? true` says that the stop of the held shell did not
   end it."
  [argv opts]
  (run/run-bounded argv opts))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (let [h (drain-stream (java.io.ByteArrayInputStream. (.getBytes "hello world")) {:max-bytes 5})]
    @(:future h)
    [(overflowed? h) (drained-text h)])
  :leave-this-here)
