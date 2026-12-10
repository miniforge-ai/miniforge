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
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stop-grace-seconds
  "Seconds between TERM and KILL to the command's process group."
  2)

(def ^{:stratum 0} host-grace-ms
  "How much longer the host waits for the runtime CLI than the command's
   deadline: time for the supervisor to stop the command and exit."
  10000)

(def ^{:stratum 0} ms-per-second
  "Milliseconds in a second: the supervisor's `sleep` takes whole seconds."
  1000.0)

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
  "Whole seconds for `timeout-ms`, at least 1."
  [timeout-ms]
  (max 1 (long (Math/ceil (/ timeout-ms ms-per-second)))))

(def ^{:stratum 1} supervisor-script
  "POSIX sh, run as `sh -c <script> sh <seconds> <argv>`. At the deadline it
   sends TERM, then KILL `stop-grace-seconds` later, to the command's process
   group and exits with the timeout code; otherwise it exits with the
   command's status and kills what is left of the group. Without `setsid`
   only the command itself is tracked. The command's stdin is empty, and the
   script writes no files."
  (str/join
   "\n"
   ["d=$1; shift"
    ;; A background job is no group leader without job control; setsid makes it one.
    "if command -v setsid >/dev/null 2>&1; then setsid \"$@\" & else \"$@\" & fi"
    "c=$!"
    "("
    ;; Reaps the killed sleep: a PID 1 that reaps nothing would keep it as a zombie.
    "  trap 'kill \"$z\" 2>/dev/null; wait \"$z\" 2>/dev/null; exit 0' TERM"
    "  sleep \"$d\" & z=$!; wait \"$z\""
    ;; Past the deadline, the supervisor's stop must not cut the KILL short.
    "  trap '' TERM"
    "  kill -TERM -\"$c\" 2>/dev/null || kill -TERM \"$c\" 2>/dev/null"
    (str "  sleep " stop-grace-seconds)
    "  kill -KILL -\"$c\" 2>/dev/null || kill -KILL \"$c\" 2>/dev/null"
    (str "  exit " process/timeout-exit-code)
    ;; The watchdog holds none of the runtime CLI's streams open.
    ") </dev/null >/dev/null 2>&1 &"
    "w=$!"
    ;; Each wait drops the shell's notice of a stopped job; the command's stderr is its own.
    "wait \"$c\" 2>/dev/null; s=$?"
    "kill \"$w\" 2>/dev/null"
    "wait \"$w\" 2>/dev/null; t=$?"
    "kill -KILL -\"$c\" 2>/dev/null"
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
    (into ["sh" "-c" supervisor-script "sh" (str (deadline-seconds timeout-ms))] argv)
    (vec argv)))

(comment
  (supervised-argv 1500 (command-argv "make test"))
  (host-timeout-ms 1500))
