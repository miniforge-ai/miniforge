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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline
  "Bound a command run inside an environment (a container, a pod) by the
   caller's deadline there. Stopping the host's `docker exec` or `kubectl
   exec` leaves the command running, so a supervisor shell in the environment
   stops the command's process group at the deadline. The host closes the
   supervisor's stdin at that deadline, so time the runtime CLI takes to
   start the supervisor counts; the supervisor's own timer is the fallback."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
   [clojure.string :as str])
  (:import
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stop-grace-seconds
  "Seconds between TERM and KILL to the command's process group."
  2)

(def ^{:stratum 0} supervisor-failure-exit-code
  "The supervisor's status when its pipe names a pid it cannot have started:
   it then signals nothing. 125, as coreutils `timeout` uses for its own
   failure."
  125)

(def ^{:stratum 0} host-grace-ms
  "How much longer the host waits for the runtime CLI than the command's
   deadline: time for the supervisor to stop the command and exit. For a
   command still running at its deadline, a runtime CLI that passes on
   the supervisor's exit returns within about `stop-grace-seconds` of that
   deadline, since the supervisor waits that long between TERM and KILL. A
   CLI that does not exit is stopped at the end of this grace, and
   stopping it can take up to twice `process/graceful-shutdown-ms` more.
   On such a runtime the capsule's release, under its own bounds, then
   sets when the run ends."
  10000)

(def ^{:stratum 0} ms-per-second
  "Milliseconds in a second."
  1000)

(defn ^{:stratum 0} command-argv
  "A string `command` runs under `sh -c`; an argv runs as it is."
  [command]
  (if (string? command)
    ["sh" "-c" command]
    command))

(defn ^{:stratum 0} bounded?
  "True when `timeout-ms` sets a deadline: a positive number."
  [timeout-ms]
  (and (number? timeout-ms) (pos? timeout-ms)))

(defn ^{:stratum 0} budget-ms
  "The whole milliseconds left before `close-at` (System/nanoTime units), at
   least 1."
  [close-at]
  (max 1 (deadline/ceil-ms (deadline/remaining-ns close-at))))

(defn ^{:stratum 0} mark-timed-out
  "`result`, an `execute!` result just returned, with `:timed-out? true`
   when the command was stopped at `close-at` (System/nanoTime units; nil
   for no deadline). The supervisor and the host's bound both end a call
   with the timeout code, and only once the deadline has passed; the same
   code before then is the command's own."
  [result close-at]
  (cond-> result
    (and close-at
         (= process/timeout-exit-code (get-in result [:data :exit-code]))
         (deadline/expired? close-at))
    (assoc :timed-out? true)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call-deadline
  "When `timeout-ms` sets a deadline, where it falls (System/nanoTime units)
   for a call that began at `started`; nil otherwise."
  [started timeout-ms]
  (when (bounded? timeout-ms)
    (+ started (* timeout-ms deadline/nanos-per-ms))))

(defn ^{:stratum 1} deadline-seconds
  "`timeout-ms` as decimal seconds to the millisecond, rounded up. The
   digits are ASCII whatever the JVM's default locale: `sleep` reads no
   others, and would fall back to whole seconds."
  [timeout-ms]
  (let [ms (long (Math/ceil timeout-ms))]
    (String/format Locale/ROOT "%d.%03d"
                   (to-array [(quot ms ms-per-second) (rem ms ms-per-second)]))))

(defn ^{:stratum 1} whole-seconds
  "`timeout-ms` as whole seconds, rounded up, at least 1: for a `sleep` that
   takes no fractions."
  [timeout-ms]
  (max 1 (long (Math/ceil (/ timeout-ms (double ms-per-second))))))

(def ^{:stratum 1} supervisor-script
  "POSIX sh, run as `sh -c <script> sh <seconds> <whole-seconds> <argv>` with
   the host's stdin, which the host closes at the caller's deadline. At that
   EOF, or at its own deadline (to the millisecond; to the second, rounded
   up, where `sleep` takes no fractions), whichever comes first, it sends
   TERM, and KILL `stop-grace-seconds` later, to the command's process group
   and exits with the timeout code. Otherwise it exits with the command's
   status and kills what is left of the group. Without `setsid` only the
   command itself is tracked. The command's stdin is empty, its environment
   is the caller's, and the script writes no files. Before any `kill` it
   checks each pid it read: one that is empty, not a number, 0 or 1 makes it
   exit `supervisor-failure-exit-code` without signalling, since
   `kill -KILL -1` would reach every process the user owns. Shell options
   the caller exported, errexit among them, change nothing: each status the
   script expects to be nonzero is tested.

   A timer and a reader of the host's stdin each run under a background
   subshell, and the command in the foreground, since a background job
   ignores INT and QUIT. Each writes to one pipe the pid it started, then
   that process's end; the pipe's reader acts on the first end. No shell
   here may set a trap: bash can hold a trapped signal that lands as `wait`
   starts until that wait ends."
  (str/join
   "\n"
   [;; fd 3 keeps the host's stdin (a background job's is /dev/null), 4 and 5 the command's
    ;; stdout and stderr. Shell messages, job notices among them, go nowhere.
    "exec 3<&0 4>&1 5>&2 >/dev/null 2>&1"
    ;; Each line on the pipe is a start (`t`, `r` or `c`, then a pid) or an end. No
    ;; variable is set on this side of it: one the caller exported would stay exported,
    ;; and the command would get the supervisor's value.
    "{"
    ;; A `sleep` that takes no fractions fails at once; the timer then sleeps whole seconds.
    "  ( exec 3<&- 4>&- 5>&-; d=$1; sleep 0.001 || d=$2"
    "    sleep \"$d\" >/dev/null & echo \"t $!\"; wait \"$!\" || :; echo deadline ) &"
    "  shift 2"
    "  ( exec 4>&- 5>&-; cat <&3 >/dev/null 3<&- & exec 3<&-; echo \"r $!\"; wait \"$!\" || :; echo eof ) &"
    ;; setsid makes the command a group leader, which no job is without job control.
    ;; Unquoted, so a host without one leaves no word. The status is taken in an `if`,
    ;; where an inherited errexit does not stop the shell.
    "  if $(command -v setsid >/dev/null && echo setsid) sh -c 'echo \"c $$\"; exec \"$@\" </dev/null 3<&- >&4 2>&5 4>&- 5>&-' sh \"$@\""
    "  then echo \"x 0\"; else echo \"x $?\"; fi"
    "  exec 3<&- 4>&- 5>&-"
    ;; Reap the subshells here: PID 1 in a container may not.
    "  wait"
    "} | {"
    "  exec 3<&- 4>&- 5>&-"
    ;; Set here, so none comes from the environment.
    "  c= t= r= e="
    ;; A start comes before its end, but the three come in no set order.
    "  while read k v; do"
    "    case $k in c) c=$v;; t) t=$v;; r) r=$v;; *) e=${e:-$k$v};; esac"
    "    [ -n \"$e\" ] && [ -n \"$c\" ] && [ -n \"$t\" ] && [ -n \"$r\" ] && break"
    "  done"
    (str "  for p in \"$c\" \"$t\" \"$r\"; do case $p in ''|*[!0-9]*|0|1) exit "
         supervisor-failure-exit-code ";; esac; done")
    ;; The timer and the stdin reader have nothing to clean up. A `kill` fails when its
    ;; target has already ended.
    "  kill -KILL \"$t\" \"$r\" || :"
    "  case $e in x*) kill -KILL -\"$c\" || :; exit \"${e#x}\";; esac"
    "  kill -TERM -\"$c\" || kill -TERM \"$c\" || :"
    (str "  sleep " stop-grace-seconds)
    "  kill -KILL -\"$c\" || kill -KILL \"$c\" || :"
    (str "  exit " process/timeout-exit-code)
    "}"]))

(defn ^{:stratum 1} stdin-args
  "The runtime CLI flag that passes the host's stdin to the supervisor, when
   `timeout-ms` sets a deadline. `kubectl exec` and the OCI runtimes all
   spell it `-i`."
  [timeout-ms]
  (if (bounded? timeout-ms) ["-i"] []))

(defn ^{:stratum 1} host-timeout-ms
  "Later than `timeout-ms`, so the supervisor stops the command before the
   host stops the CLI, and the host's wait can end after the command's
   deadline (`host-grace-ms` says by how much). Unchanged when
   `timeout-ms` sets no deadline."
  [timeout-ms]
  (if (bounded? timeout-ms)
    (+ timeout-ms host-grace-ms)
    timeout-ms))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} supervised-argv
  "`argv` under the supervisor. Unchanged when `timeout-ms` sets no deadline."
  [timeout-ms argv]
  (if (bounded? timeout-ms)
    (into ["sh" "-c" supervisor-script "sh"
           (deadline-seconds timeout-ms) (str (whole-seconds timeout-ms))]
          argv)
    (vec argv)))

(comment
  (supervised-argv 1500 (command-argv "make test"))
  (host-timeout-ms 1500))
