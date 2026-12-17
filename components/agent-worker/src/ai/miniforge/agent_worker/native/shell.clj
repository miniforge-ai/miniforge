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
   [clojure.java.io :as io]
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

(def ^{:stratum 0} process-identity
  "The leader's PID, start time, PID namespace and boot ID."
  #"(?:[2-9]|[1-9][0-9]+):[0-9]+:[1-9][0-9]*:[0-9a-f]{32}")

(def ^{:private true :stratum 0} process-helper
  (delay (slurp (io/resource "config/agent-worker/process_group.py"))))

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

(defn- ^{:stratum 1} process-command [operation & args]
  (str/join " " (map quote-arg (into ["python3" "-I" "-c" @process-helper operation] args))))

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

(defn ^{:stratum 2} process-probe-script []
  (str group-tool " " (process-command "probe")))

(defn ^{:stratum 2} process-identity-script [pid]
  (process-command "identity" pid))

(defn ^{:stratum 2} status-script
  "Inspect the recorded incarnation. Only read the exit after its group drains."
  [dir ref]
  (if (re-matches process-identity ref)
    (process-command "status" dir ref)
    "echo gone"))

(defn ^{:stratum 2} cancel-script
  "Mark cancellation before signaling the exact process group through a pidfd.
   A failed signal removes only this call's mark. A missing mark suppresses
   acknowledgement even if the signal was sent."
  [dir ref]
  (if (re-matches process-identity ref)
    (str "m=" (quote-arg (turn-file dir cancel-mark)) "-$$; made=0; k=0; "
         "mkdir \"$m\" 2>/dev/null && made=1; [ -e \"$m\" ] || [ -L \"$m\" ] || k=1; "
         (process-command "cancel" ref) " 2>/dev/null"
         " || { [ \"$made\" = 1 ] && rmdir \"$m\"; exit 1; }; exit $k")
    "exit 1"))

(defn ^{:stratum 2} launch-script
  "Claim and stage a turn once. The wrapper publishes its PID and incarnation
   before starting the harness. It holds the group identity until every other
   live member exits, then records the harness exit."
  ([workdir dir staging argv] (launch-script workdir dir staging argv nil))
  ([workdir dir staging argv credential-env]
   (let [close-secret (when credential-env " 3<&-")
         pid-file (turn-file dir launch-pid)
        mark (quote-arg (turn-file dir cancel-mark))
        wrapper (str (when credential-env "unset mf_model_token; IFS= read -r mf_model_token || exit 1; exec </dev/null; ")
                     "c=0; trap \"\" TERM; identity=$("
                     (process-command "identity") " \"$$\") || exit 1; "
                     "printf '%s\\n' \"$identity\" > " (quote-arg (str pid-file ".new")) " && mv "
                     (quote-arg (str pid-file ".new")) " " (quote-arg pid-file)
                     " || exit 1; printf '%s\\n' \"$identity\"; exec > /dev/null; trap c=1 TERM; "
                     "( for f in " mark "*; do { [ -e \"$f\" ] || [ -L \"$f\" ]; } && exit " sigterm-exit "; done; "
                     "[ \"$c\" = 1 ] && exit " sigterm-exit "; " (when credential-env (str credential-env "=\"$mf_model_token\" "))
                     "exec \"$@\" ) < " (quote-arg (turn-file dir "prompt.txt"))
                     " > " (quote-arg (turn-file dir "out.jsonl"))
                     " 2> " (quote-arg (turn-file dir "err.log"))
                     "; result=$?; " (when credential-env "unset mf_model_token; ") "trap \"\" TERM; until "
                     (process-command "drain") " \"$$\"; do sleep 1; done; echo \"$result\" > " (quote-arg (turn-file dir "exit")))
        discard (str "rm -f " (quote-arg staging) "/*" close-secret "; rmdir " (quote-arg staging) " 2>/dev/null" close-secret "; ")
        release (str "rmdir " (quote-arg (turn-file dir "launch")) close-secret "; exit 1")]
    (str (when credential-env (str "exec 3<&0 0</dev/null; unset " credential-env " mf_model_token; "))
         "cd " (quote-arg workdir) " && if mkdir " (quote-arg (turn-file dir "launch")) " 2>/dev/null" close-secret "; then if mv "
         (quote-arg staging) "/* " (quote-arg dir) close-secret " && rmdir " (quote-arg staging) close-secret "; then p=$("
         (command-line (into [group-tool "sh" "-c" wrapper "harness"] argv)) " 2>/dev/null " (when credential-env "<&3 3<&- ") "&); if [ -n \"$p\" ]; then "
         "echo \"$p\"; else rm -f " (quote-arg (str pid-file ".new")) close-secret "; " release "; fi; else "
         discard release "; fi; else " discard "p=$(cat " (quote-arg pid-file)
         " 2>/dev/null" close-secret ") || exit " claimed-exit "; echo \"$p claimed\"; fi"))))

(comment (process-probe-script))
