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
   stops the command's process group at the deadline."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
   [clojure.string :as str])
  (:import
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stop-grace-seconds
  "Seconds between TERM and KILL to the command's process group."
  2)

(def ^{:stratum 0} host-grace-ms
  "How much longer the host waits for the runtime CLI than the command's
   deadline: time for the supervisor to stop the command and exit."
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

;------------------------------------------------------------------------------ Layer 1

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
  "POSIX sh, run as `sh -c <script> sh <seconds> <whole-seconds> <argv>`. At
   the deadline (to the millisecond; to the second, rounded up, where `sleep`
   takes no fractions) it sends TERM, then KILL `stop-grace-seconds` later, to
   the command's process group and exits with the timeout code. Otherwise it
   exits with the command's status and kills what is left of the group.
   Without `setsid` only the command itself is tracked. The command's stdin is
   empty, and the script writes no files."
  (str/join
   "\n"
   ["d=$1; D=$2; shift 2"
    ;; A background job is no group leader without job control; setsid makes it one.
    "if command -v setsid >/dev/null 2>&1; then setsid \"$@\" & else \"$@\" & fi"
    "c=$!"
    ;; Job notices and other shell messages go nowhere; the started command keeps its stderr.
    "exec 2>/dev/null"
    "("
    ;; `$!` names a sleep as soon as it forks, before a trap can run; `p` is its value before any.
    "  p=$!"
    ;; KILL: a TERM to a sleep still forking is lost. The wait reaps it, as PID 1 may not.
    "  trap '[ \"$!\" = \"$p\" ] || { kill -KILL \"$!\"; wait \"$!\"; }; exit 0' TERM"
    ;; A TERM that lands while the trap is being set is dropped; one is sent only once the command is reaped.
    "  kill -0 \"$c\" || exit 0"
    ;; A `sleep` that takes no fractions fails at once; it then sleeps whole seconds.
    "  sleep \"$d\" & wait \"$!\" || { sleep \"$D\" & wait \"$!\"; }"
    ;; Past the deadline, the supervisor's stop must not cut the KILL short.
    "  trap '' TERM"
    "  kill -TERM -\"$c\" || kill -TERM \"$c\""
    (str "  sleep " stop-grace-seconds)
    "  kill -KILL -\"$c\" || kill -KILL \"$c\""
    (str "  exit " process/timeout-exit-code)
    ;; The watchdog holds none of the runtime CLI's streams open.
    ") </dev/null >/dev/null &"
    "w=$!"
    "wait \"$c\"; s=$?"
    "kill \"$w\""
    "wait \"$w\"; t=$?"
    "kill -KILL -\"$c\""
    (str "[ \"$t\" = " process/timeout-exit-code " ] && exit " process/timeout-exit-code)
    "exit \"$s\""]))

(defn ^{:stratum 1} host-timeout-ms
  "Later than `timeout-ms`, so the supervisor stops the command before the
   host stops the CLI. Unchanged when `timeout-ms` sets no deadline."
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
