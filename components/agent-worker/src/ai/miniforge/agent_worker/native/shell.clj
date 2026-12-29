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
   [ai.miniforge.agent-worker.messages :as msg]
   [clojure.string :as str])
  (:import [java.net URLEncoder]))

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

(defn ^{:stratum 0} process-ref
  "A turn's directory and its wrapper's `<pid>.<start time>`. Linux can
   reuse the pid; the start time, in clock ticks since boot, tells the two
   apart."
  [dir id]
  (str dir "#" id))

(def ^{:stratum 0} cancel-mark
  "The name prefix of the marks a cancel makes in the turn directory before
   it signals; the wrapper counts anything named with it."
  "cancel")

(def ^{:stratum 0} launch-pid
  "Where a turn's first launch records the wrapper's identity (`process-ref`), under the `launch/` directory that claims the turn."
  "launch/pid")

(def ^{:stratum 0} process-identity
  "A wrapper's identity as a launch prints and records it (`process-ref`): a pid `cancel-script` takes, 2 or more without a leading zero, and its start time."
  #"(?:[2-9]|[1-9][0-9]+)\.[0-9]+")

(def ^{:stratum 0} group-scans
  "How many scans of the process table a status or cancel line makes
   before it gives up on one that settles whether the turn's group lives.
   A busy environment may never settle, and the line runs under the
   caller's timeout, so a few tries stand in for waiting."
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

(defn ^{:stratum 0} turn-mark
  "The environment entry every process a turn starts inherits, so one whose
   group leader has gone can still be told from a later group's. The
   directory is URL-encoded: `group-check` reads entries as lines, so a
   newline in one would break it."
  [dir]
  (str "MINIFORGE_WORKER_TURN=" (URLEncoder/encode dir "UTF-8")))

(defn ^{:stratum 0} split-ref
  "`[dir id]` from a process reference; the id follows the last `#`, so a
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

(defn ^{:stratum 1} group-check
  "Shell text defining `live`: it succeeds while a live member of the
   turn's process group remains, fails when none does, and ends the line with
   exit 1 when it cannot tell. While a process has the wrapper's pid, its
   start time decides whose group it is. After that, one member with
   `turn-mark` does: Linux lets a process join only a group of its own
   session, and reuses no number while a member remains. It cannot tell when a
   process's tasks or a stat are unreadable, when no member that outlived the
   wrapper is marked, while new processes keep outrunning its scan, or when `id` is not a `process-identity`."
  [dir id]
  (let [[pid start] (str/split id #"\.")]
    (str (when-not (re-matches process-identity id) "exit 1; ") "[ -d /proc/self/task ] || exit 1; "
         "rd() { t=; l=; { while IFS= read -r l || [ -n \"$l\" ]; do t=\"$t$l \"; l=; done < \"$1\"; } 2>/dev/null; }; "
         "mk() { { tr '\\000\\012' '\\012\\040' < \"$1\"; } 2>/dev/null | ( while IFS= read -r l; do [ \"$l\" = "
         (quote-arg (turn-mark dir)) " ] && exit 0; done; exit 1 ); }; "
         "live() { n=0; while :; do u=; read -r _ _ _ _ a < /proc/loadavg || exit 1; "
         "for d in /proc/[0-9]*; do for f in \"$d\"/task/[0-9]*; do rd \"$f/stat\"; "
         "case \"$t\" in *\") \"*) ;; *) [ \"$f\" != \"$d/task/[0-9]*\" ] || f=$d; [ -e \"$f\" ] && exit 1; continue;; esac; set -- ${t##*) }; "
         "[ \"$3\" = " (quote-arg pid) " ] && [ \"$1\" != Z ] || continue; "
         "rd " (quote-arg (str "/proc/" pid "/stat"))
         "; case \"$t\" in *\") \"*) set -- ${t##*) }; [ \"${20}\" = " (quote-arg start) " ]; return;; esac; "
         "mk \"$f/environ\" && return 0; [ -e \"$f\" ] && u=1; done; done; "
         "read -r _ _ _ _ b < /proc/loadavg || exit 1; [ \"$a\" = \"$b\" ] && [ -z \"$u\" ] && return 1; n=$((n+1)); "
         "[ \"$n\" -lt " group-scans " ] || { echo " (quote-arg (msg/t :status/group-unsettled)) " >&2; exit 1; }; done; }; ")))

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

(defn ^{:stratum 2} status-script
  "Running while any live member of the turn's process group remains. Only
   then does the exit file count, since the harness can write it early."
  [dir id]
  (let [exit-file (quote-arg (turn-file dir "exit"))]
    (str (group-check dir id) "if live; then echo running; elif [ -f " exit-file " ]; then cat " exit-file "; else echo gone; fi")))

(defn ^{:stratum 2} cancel-script
  "Mark the turn cancelled, then signal its process group. Exits nonzero,
   its own mark removed, when nothing was signalled, and nonzero too when it
   signalled but left no mark, since a harness not started yet could still
   start. An id of 0 or 1 is refused: `kill -0` and `-1` reach far more than
   the turn. busybox ash, dash and bash all read `kill -TERM -<id>` as a
   group."
  [dir id]
  (str "p=" (quote-arg (first (str/split id #"\."))) "; case \"$p\" in ''|0*|1|*[!0-9]*) exit 1 ;; esac; " (group-check dir id)
       "m=" (quote-arg (turn-file dir cancel-mark))
       "-$$; made=0; k=0; mkdir \"$m\" 2>/dev/null && made=1; [ -e \"$m\" ] || [ -L \"$m\" ] || k=1; "
       "( live ) && kill -TERM -\"$p\" 2>/dev/null || { [ \"$made\" = 1 ] && rmdir \"$m\"; exit 1; }; exit $k"))

(defn ^{:stratum 2} launch-script
  "Claim the turn once, move its inputs from `staging` and start `argv` in
   the background. Prints the wrapper's identity, followed by `claimed` when
   another call started it; exits `claimed-exit` when that call has recorded
   none yet, and 1, the claim released, when nothing started.
   The wrapper ignores TERM until its identity is recorded and sent, so no
   cancel can stop it unrecorded. It sends the identity itself, since the
   harness can write or delete the file, and ignores PIPE so a dead call
   cannot stop it.
   With `credential-env`, the line's input is a credential on one line. Only
   the harness gets it, as that environment variable; every other command
   runs with the descriptor that carries it closed."
  ([workdir dir staging argv] (launch-script workdir dir staging argv nil))
  ([workdir dir staging argv credential-env]
   (let [close-secret (when credential-env " 3<&-")
         pid-file (turn-file dir launch-pid)
         mark (quote-arg (turn-file dir cancel-mark))
         wrapper (str (when credential-env "unset mf_model_token; IFS= read -r mf_model_token || exit 1; exec </dev/null; ")
                      "c=0; trap \"\" TERM PIPE; read -r t < /proc/$$/stat && r=$(set -- ${t##*) }; echo \"$$.${20}\") || exit 1; "
                      "echo \"$r\" > " (quote-arg (str pid-file ".new")) " && mv " (quote-arg (str pid-file ".new"))
                      " " (quote-arg pid-file) " || exit 1; echo \"$r\"; exec > /dev/null; trap c=1 TERM; trap - PIPE; "
                      "( for f in " mark "*; do { [ -e \"$f\" ] || [ -L \"$f\" ]; } && exit " sigterm-exit "; done; "
                      "[ \"$c\" = 1 ] && exit " sigterm-exit "; " (when credential-env (str credential-env "=\"$mf_model_token\" "))
                      "exec \"$@\" ) < " (quote-arg (turn-file dir "prompt.txt"))
                      " > " (quote-arg (turn-file dir "out.jsonl"))
                      " 2> " (quote-arg (turn-file dir "err.log"))
                      "; result=$?; " (when credential-env "unset mf_model_token; ")
                      "echo \"$result\" > " (quote-arg (turn-file dir "exit")))
         discard (str "rm -f " (quote-arg staging) "/*" close-secret "; rmdir " (quote-arg staging) " 2>/dev/null" close-secret "; ")
         release (str "rmdir " (quote-arg (turn-file dir "launch")) close-secret "; exit 1")]
     (str (when credential-env (str "exec 3<&0 0</dev/null; unset " credential-env " mf_model_token; "))
          "export " (quote-arg (turn-mark dir)) "; cd " (quote-arg workdir) " && if mkdir " (quote-arg (turn-file dir "launch")) " 2>/dev/null" close-secret "; then if mv "
          (quote-arg staging) "/* " (quote-arg dir) close-secret " && rmdir " (quote-arg staging) close-secret "; then p=$("
          (command-line (into [group-tool "sh" "-c" wrapper "harness"] argv)) " 2>/dev/null " (when credential-env "<&3 3<&- ")
          "&); if [ -n \"$p\" ] || [ -e " (quote-arg pid-file) " ]; then echo \"$p\"; else rm -f " (quote-arg (str pid-file ".new"))
          close-secret "; " release "; fi; else " discard release "; fi; else " discard "p=$(cat " (quote-arg pid-file)
          " 2>/dev/null" close-secret ") || exit " claimed-exit "; echo \"$p claimed\"; fi"))))

(comment (status-script "/work/.miniforge/worker/1-1" "4242.100"))
