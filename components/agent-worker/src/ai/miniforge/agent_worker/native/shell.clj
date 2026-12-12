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

(def ^{:stratum 0} cancel-mark
  "The name prefix of the marks a cancel makes in the turn directory before
   it signals; the wrapper counts anything named with it."
  "cancel")

(def ^{:stratum 0} launch-pid
  "Where a turn's first launch records the wrapper's pid, under the `launch/` directory that claims the turn."
  "launch/pid")

(def ^{:stratum 0} status-scans
  "How many scans of the process table the status line makes before it
   gives up on one that no process creation interrupted."
  5)

(def ^{:stratum 0} claimed-exit
  "Exit status of a launch line that found its turn claimed and no pid
   recorded yet: the claiming launch may still start the harness."
  75)

(def ^{:stratum 0} group-tool
  "What starts a turn's wrapper as the leader of its own process group, so
   the group id is the wrapper pid the controller holds and a cancel
   signals every process the harness started. It is not POSIX, so preflight
   requires it rather than let a cancel fail once a turn runs."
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
  "A Status from the status script's output. An exit is a shell status, 0
   to 255; other text, such as a longer number something in the
   environment wrote to the exit file, is unknown."
  [out]
  (let [line (str/trim (str out))
        code (when (re-matches #"\d{1,3}" line) (parse-long line))]
    (cond
      (= "running" line) {:status/state :state/running :status/exit nil}
      (and code (<= code 255)) {:status/state (cond (zero? code) :state/completed
                                                    (= sigterm-exit code) :state/cancelled
                                                    :else :state/failed)
                                :status/exit code}
      :else {:status/state :state/unknown :status/exit nil})))

(defn ^{:stratum 1} command-line [argv] (str/join " " (map quote-arg argv)))

(defn ^{:stratum 1} status-script
  "Running while any live, non-zombie member of the turn's process group
   (whose id is the wrapper `pid`) remains: the wrapper until it records the
   exit, and any tool that ignored TERM and outlived it. Only then does the
   exit file count, since the harness can write files and could write that
   one early. A PID 1 that never reaps leaves zombies, so the state is read
   from each thread's `/proc/<pid>/task/<tid>/stat` after its command name,
   not from `kill -0`; a process whose leading thread ended shows as a
   zombie in its own stat while its other threads still run. A stat is read
   whole, line by line, since a task's name can hold a newline; one that
   cannot be read, or reads without the `) ` that ends the name, fails the
   line while its task remains, so an unreadable member never counts as
   gone. The scan reads with shell builtins, so it
   starts no process, and counts as finding no member only when the pid
   namespace's last allocated pid (`/proc/loadavg`) is the same before and
   after it: a tool forked during the scan, after the members listed at its
   start had exited, would otherwise go unseen. A scan that never settles
   fails the line."
  [dir pid]
  (let [exit-file (quote-arg (turn-file dir "exit"))]
    (str "[ -d /proc/self/task ] || exit 1; n=0; while :; do read -r _ _ _ _ a < /proc/loadavg || exit 1; "
         "for f in /proc/[0-9]*/task/[0-9]*/stat; do "
         "t=; { while IFS= read -r l; do t=\"$t$l \"; done < \"$f\"; } 2>/dev/null; "
         "case \"$t\" in *\") \"*) ;; *) [ -e \"${f%/stat}\" ] && exit 1; continue;; esac; set -- ${t##*) }; "
         "if [ \"$3\" = " (quote-arg pid) " ] && [ \"$1\" != Z ]; then echo running; exit 0; fi; done; "
         "read -r _ _ _ _ b < /proc/loadavg || exit 1; [ \"$a\" = \"$b\" ] && break; n=$((n+1)); "
         "[ \"$n\" -lt " status-scans " ] || { echo 'the process table kept changing' >&2; exit 1; }; done; "
         "if [ -f " exit-file " ]; then cat " exit-file "; else echo gone; fi")))

(defn ^{:stratum 1} cancel-script
  "Signal the turn's whole process group, whose id is the wrapper `pid`, so
   tools the harness started stop with it; the wrapper only handles TERM and
   then records the exit. `kill -TERM -<id>` is the form busybox ash, dash
   and bash all signal a group with: dash and bash 3.2 read the id in
   `-s TERM -<id>` as an option, and busybox reads `--` as a bad pid. An
   empty, zero-led, 1 or non-numeric id is refused, since `-0` and `-1`
   signal far more than the turn. Before signalling it marks the turn
   `cancel` in `dir`, which the wrapper checks after it forks the harness,
   so a TERM that reaches the wrapper before the harness exists still stops
   it. Each cancel makes its own mark, `cancel-<its shell pid>`, a
   directory: `mkdir` follows no link, and anything named with the prefix
   counts, a dangling link included. Exits nonzero when nothing was
   signalled, so the request reports false, and then removes its own mark,
   leaving nothing behind to stop a later start; a concurrent cancel that
   did signal keeps its own.
   A mark it can neither make nor find still signals, but exits nonzero:
   a harness not started yet could then still start. Its flags are set
   before use, so none is inherited from the environment's shell."
  [dir pid]
  (str "p=" (quote-arg pid) "; case \"$p\" in ''|0*|1|*[!0-9]*) exit 1 ;; esac; m=" (quote-arg (turn-file dir cancel-mark))
       "-$$; made=0; k=0; mkdir \"$m\" 2>/dev/null && made=1; [ -e \"$m\" ] || [ -L \"$m\" ] || k=1; kill -TERM -\"$p\" 2>/dev/null"
       " || { [ \"$made\" = 1 ] && rmdir \"$m\"; exit 1; }; exit $k"))

(defn ^{:stratum 1} present-script [cmd] (str "command -v " (quote-arg cmd) " > /dev/null"))

(defn ^{:stratum 1} credential-script
  "Exit zero when any of `names` is set and non-empty, printing nothing."
  [names]
  (let [safe (sort (filter #(re-matches env-name %) names))]
    (str "test -n \"" (str/join (map #(str "${" % ":-}") safe)) "\"")))

(defn ^{:stratum 1} absent-script
  "Exits zero only when nothing, not even a dangling link, is at `path`. A
   path under a directory that cannot be searched also tests as missing, so
   absence counts only when the nearest existing ancestor is a directory
   this user can search. A link on the way up, at `path` or above it, whose
   target cannot be reached also tests as missing, so meeting one refuses
   absence: the target may be under a directory this user cannot search."
  [path]
  (str "p=" (quote-arg path) "; while [ ! -e \"$p\" ]; do [ -L \"$p\" ] && exit 1; q=\"${p%/*}\"; "
       "[ \"$q\" = \"$p\" ] && exit 1; p=\"${q:-/}\"; done; [ \"$p\" != " (quote-arg path) " ] && [ -d \"$p\" ] && [ -x \"$p\" ]"))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch-script
  "Start the turn once. Making `launch/` claims it; only the call that made it
   moves its inputs from `staging` into the turn directory, so a retry never
   rewrites what a running harness reads. That call runs `argv` in `workdir` in
   the background with the prompt on stdin and its stream and errors in files.
   Before it runs the harness, the wrapper ignores TERM and records its own
   pid, written aside and renamed so no reader sees it half written; then it
   closes its stdout, and only then does the call print the pid it started, not
   the file the harness can write. So no caller holds the pid, and no cancel
   can signal it, until the wrapper ignores TERM and its pid is recorded; a
   cancel cannot kill the wrapper half started and leave no pid and no exit.
   When the wrapper ends without recording its pid, nothing started, so the
   call releases the claim and exits 1, and a retry can launch. A launch shell
   that dies after starting the wrapper leaves no harness running unrecorded,
   and a claim whose wrapper never recorded stays without a pid, so its turn
   stays in flight. The wrapper runs under `group-tool`, which does not fork
   for a background job, so it leads a group whose id is that pid and the
   harness runs in it. The wrapper then handles TERM by noting it (a handler,
   not an ignore, so the harness keeps the default) and writes the exit status
   once the harness ends. It runs the harness from a subshell, which resets
   that handler, checks for a cancel mark or a noted TERM and execs it: a
   cancel marks before it signals, so either the subshell sees the mark and
   exits `sigterm-exit`, or the signal finds the harness's process. The noted
   TERM starts at 0, so none is inherited from the environment. When moving the
   inputs fails, nothing started, so that call removes the claim and its staged
   inputs and exits 1, and a retry can launch. A call that finds the turn
   claimed removes its own staged inputs and prints the recorded pid followed
   by `claimed`, so its caller checks that the turn was launched for its call,
   or exits `claimed-exit` when none is recorded yet."
  [workdir dir staging argv]
  (let [pid-file (turn-file dir launch-pid)
        mark (quote-arg (turn-file dir cancel-mark))
        wrapper (str "c=0; trap \"\" TERM; echo $$ > " (quote-arg (str pid-file ".new")) " && mv " (quote-arg (str pid-file ".new"))
                     " " (quote-arg pid-file) " || exit 1; exec > /dev/null; trap c=1 TERM; "
                     "( for f in " mark "*; do { [ -e \"$f\" ] || [ -L \"$f\" ]; } && exit " sigterm-exit "; done; "
                     "[ \"$c\" = 1 ] && exit " sigterm-exit "; exec \"$@\" ) < " (quote-arg (turn-file dir "prompt.txt"))
                     " > " (quote-arg (turn-file dir "out.jsonl"))
                     " 2> " (quote-arg (turn-file dir "err.log"))
                     "; echo $? > " (quote-arg (turn-file dir "exit")))
        discard (str "rm -f " (quote-arg staging) "/*; rmdir " (quote-arg staging) " 2>/dev/null; ")
        release (str "rmdir " (quote-arg (turn-file dir "launch")) "; exit 1")]
    (str "cd " (quote-arg workdir) " && if mkdir " (quote-arg (turn-file dir "launch")) " 2>/dev/null; then if mv "
         (quote-arg staging) "/* " (quote-arg dir) " && rmdir " (quote-arg staging) "; then p=$("
         (command-line (into [group-tool "sh" "-c" wrapper "harness"] argv)) " 2>/dev/null & echo \"$!\"); if [ -e "
         (quote-arg pid-file) " ]; then echo \"$p\"; else rm -f " (quote-arg (str pid-file ".new")) "; " release "; fi; else "
         discard release "; fi; else " discard "p=$(cat " (quote-arg pid-file)
         " 2>/dev/null) || exit " claimed-exit "; echo \"$p claimed\"; fi")))
