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
   caller's deadline there, not only on the host. Stopping the host's
   `docker exec` or `kubectl exec` client leaves the command running in the
   environment, so a supervisor shell runs there: it starts the command in
   its own session, and at the deadline stops that session's process group,
   the command and its children."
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

(defn ^{:stratum 0} deadline-seconds
  "Whole seconds for `timeout-ms`, at least 1."
  [timeout-ms]
  (max 1 (long (Math/ceil (/ timeout-ms 1000.0)))))

(defn ^{:stratum 0} bounded?
  "True when `timeout-ms` sets a deadline: a positive number."
  [timeout-ms]
  (and (number? timeout-ms) (pos? timeout-ms)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} supervisor-script
  "POSIX sh, run in the environment as `sh -c <script> sh <seconds> <argv>`.
   `setsid` makes the command a session and process-group leader, since a
   background job without job control is never one; its pid is then the
   group's id. Without `setsid`, only the command itself is stopped. The
   command's stdin is empty, as for a background job; neither adapter
   attaches one. The watchdog's output goes nowhere, so it never holds the
   runtime CLI's streams open, and it stops its own `sleep` when told to
   stop. The supervisor's own notice of a stopped job is dropped; the
   command's output is not. A command the watchdog stopped exits with the
   timeout code once the watchdog has sent KILL, so a child that ignores
   TERM is stopped too; one that finished exits with its own status."
  (str/join
   "\n"
   ["d=$1; shift"
    "f=\"${TMPDIR:-/tmp}/miniforge-deadline.$$\"; rm -f \"$f\""
    "if command -v setsid >/dev/null 2>&1; then setsid \"$@\" & else \"$@\" & fi"
    "c=$!"
    "("
    "  trap 'kill \"$z\" 2>/dev/null; exit 0' TERM"
    "  sleep \"$d\" & z=$!; wait \"$z\""
    "  : > \"$f\""
    "  kill -TERM -\"$c\" 2>/dev/null || kill -TERM \"$c\" 2>/dev/null"
    (str "  sleep " stop-grace-seconds)
    "  kill -KILL -\"$c\" 2>/dev/null || kill -KILL \"$c\" 2>/dev/null"
    ") </dev/null >/dev/null 2>&1 &"
    "w=$!"
    "wait \"$c\" 2>/dev/null; s=$?"
    (str "if [ -e \"$f\" ]; then wait \"$w\"; rm -f \"$f\"; exit " process/timeout-exit-code "; fi")
    "kill \"$w\" 2>/dev/null"
    "exit \"$s\""]))

(defn ^{:stratum 1} host-timeout-ms
  "The host's bound on the runtime CLI for a command with `timeout-ms`:
   later than the deadline in the environment, so the supervisor stops the
   command first. Unchanged when `timeout-ms` sets none."
  [timeout-ms]
  (if (bounded? timeout-ms)
    (+ timeout-ms host-grace-ms)
    timeout-ms))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} supervised-argv
  "`argv` run under the supervisor with a deadline of `timeout-ms`, as the
   argv to start in the environment. Unchanged when `timeout-ms` sets none."
  [timeout-ms argv]
  (if (bounded? timeout-ms)
    (into ["sh" "-c" supervisor-script "sh" (str (deadline-seconds timeout-ms))] argv)
    (vec argv)))
