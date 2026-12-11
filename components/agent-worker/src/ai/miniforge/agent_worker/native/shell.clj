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
(ns ai.miniforge.agent-worker.native.shell
  "The POSIX shell lines a native worker runs inside the environment. Every
   argument is single-quoted; the prompt travels in a file, never on a
   command line."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sigterm-exit
  "Exit status of a process ended by SIGTERM (128 + 15): a cancelled turn."
  143)

(def ^{:stratum 0} run-root
  "Directory under the workdir that holds each turn's files."
  ".miniforge/worker")

(def ^{:stratum 0} env-name
  "A POSIX environment variable name; anything else never reaches a script."
  #"[A-Za-z_][A-Za-z0-9_]*")

(defn ^{:stratum 0} quote-arg
  [s]
  (str "'" (str/replace (str s) "'" "'\\''") "'"))

(defn ^{:stratum 0} turn-file [dir file] (str dir "/" file))

(defn ^{:stratum 0} process-ref [dir pid] (str dir "#" pid))

(def ^{:stratum 0} launch-pid
  "Where a turn's first launch records the wrapper's pid, under the `launch/` directory that claims the turn."
  "launch/pid")

(def ^{:stratum 0} group-tool
  "What starts the harness as the leader of its own process group, so a
   cancel signals every process the harness started. It is not POSIX, so
   preflight requires it rather than let a cancel fail once a turn runs."
  "setsid")

(defn ^{:stratum 0} split-ref
  "`[dir pid]` from a process reference; the pid follows the last `#`, so a
   workdir may contain one."
  [ref]
  (let [i (str/last-index-of ref "#")]
    [(subs ref 0 i) (subs ref (inc i))]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-dir
  "A turn's directory under `workdir`. Trailing separators are dropped, so a
   workdir such as `/work/` gives no empty path segment, which the
   environment's file scope refuses."
  [workdir attempt turn]
  (str (str/replace workdir #"/+\z" "") "/" run-root "/" attempt "-" turn))

(defn ^{:stratum 1} status-of
  "A Status from the status script's output."
  [out]
  (let [line (str/trim (str out))]
    (cond
      (= "running" line) {:status/state :state/running :status/exit nil}
      (re-matches #"\d+" line) (let [code (parse-long line)]
                                 {:status/state (cond (zero? code) :state/completed
                                                      (= sigterm-exit code) :state/cancelled
                                                      :else :state/failed)
                                  :status/exit code})
      :else {:status/state :state/unknown :status/exit nil})))

(defn ^{:stratum 1} command-line [argv] (str/join " " (map quote-arg argv)))

(defn ^{:stratum 1} status-script
  "Running while the wrapper lives and is no zombie (a PID 1 that never
   reaps leaves one), since the harness may write the exit file early; and
   while a live member of the turn's process group does, since a tool that
   ignores TERM can outlive the harness and the exit the wrapper recorded.
   Group membership is read from each `/proc/<pid>/stat` after its command name."
  [dir pid]
  (str "s=$(cut -d' ' -f3 /proc/" (quote-arg pid) "/stat 2>/dev/null); if [ -n \"$s\" ] && [ \"$s\" != Z ]; then echo running; exit 0; fi; "
       "g=$(cat " (quote-arg (turn-file dir "pgid")) " 2>/dev/null); for f in /proc/[0-9]*/stat; do t=$(cat \"$f\" 2>/dev/null) || continue; "
       "set -- ${t##*) }; if [ -n \"$g\" ] && [ \"$3\" = \"$g\" ] && [ \"$1\" != Z ]; then echo running; exit 0; fi; done; "
       "if [ -f " (quote-arg (turn-file dir "exit")) " ]; then cat " (quote-arg (turn-file dir "exit")) "; else echo gone; fi"))

(defn ^{:stratum 1} cancel-script
  "Signal the harness's whole process group (the id `launch-script` wrote to
   `pgid`), so tools it started stop with it; the wrapper sits outside the
   group and records the exit. `kill -TERM -<id>` is the form busybox ash,
   dash and bash all signal a group with: dash and bash 3.2 read the id in
   `-s TERM -<id>` as an option, and busybox reads `--` as a bad pid. An
   empty, zero-led, 1 or non-numeric id is refused, since `-0` and `-1`
   signal far more than the turn. Exits nonzero when nothing was signalled,
   so the request reports false."
  [dir]
  (str "p=$(cat " (quote-arg (turn-file dir "pgid")) " 2>/dev/null); case \"$p\" in ''|0*|1|*[!0-9]*) exit 1 ;; esac; "
       "kill -TERM -\"$p\" 2>/dev/null"))

(defn ^{:stratum 1} present-script [cmd] (str "command -v " (quote-arg cmd) " > /dev/null"))

(defn ^{:stratum 1} credential-script
  "Exit zero when any of `names` is set and non-empty, printing nothing."
  [names]
  (let [safe (sort (filter #(re-matches env-name %) names))]
    (str "test -n \"" (str/join (map #(str "${" % ":-}") safe)) "\"")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch-script
  "Run `argv` in `workdir` in the background with the turn's prompt on stdin,
   its stream and errors in files; print the wrapper's pid. The harness runs
   under `group-tool` as its own process group, whose id goes to `pgid`; the
   wrapper waits outside that group and writes the exit status when it ends.
   Making `launch/` claims the turn, so a rerun starts nothing and prints the
   pid the first run recorded."
  [workdir dir argv]
  (str "cd " (quote-arg workdir) " && if mkdir " (quote-arg (turn-file dir "launch")) " 2>/dev/null; then ( "
       (quote-arg group-tool) " " (command-line argv)
       " < " (quote-arg (turn-file dir "prompt.txt"))
       " > " (quote-arg (turn-file dir "out.jsonl"))
       " 2> " (quote-arg (turn-file dir "err.log"))
       " & h=$!; echo \"$h\" > " (quote-arg (turn-file dir "pgid"))
       "; wait \"$h\"; echo $? > " (quote-arg (turn-file dir "exit")) " ) > /dev/null 2>&1 & echo $! > "
       (quote-arg (turn-file dir launch-pid)) "; fi; cat " (quote-arg (turn-file dir launch-pid))))
