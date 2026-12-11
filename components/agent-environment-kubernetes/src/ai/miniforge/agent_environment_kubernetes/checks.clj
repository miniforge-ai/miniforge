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
(ns ai.miniforge.agent-environment-kubernetes.checks
  "Readiness checks. Command and TCP checks run in the environment's workload
   container under `bounded-script`, which stops the check and every process
   it started at the check's timeout, so a check is reported timed out only
   once it was stopped. Two limits remain: a process that both leaves the
   check's session and clears its environment is not found, and a pid can be
   reused between reading it and killing it, as in the provider's cancel. An
   HTTP check runs `http-script` in a check pod of its own, from the pinned
   `:kubernetes/check-image`, so it needs nothing from the workload image. TCP
   and HTTP checks reach their Service's cluster IP, read from the API, never
   a name the container resolves: the workload can write its own /etc/hosts.

   The workload image needs a POSIX `sh`, `setsid`, `tr`, `grep`, `cat`,
   `sleep` and a readable /proc, and `nc` for a TCP check. Without `sh` the
   exec cannot start, so the call ends as `exec-status-unknown`; without any
   of the others the script runs nothing and the check is
   `check-unsupported`. A TCP check without `nc` has not connected."
  (:require
   [ai.miniforge.agent-environment-kubernetes.check-pod :as check-pod]
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timed-out-exit "What `bounded-script` exits with once it stopped a check at its timeout." 124)

(def ^{:stratum 0} timed-out-marker
  "The last line `bounded-script` writes to stderr once it stopped a check, which a check exiting 124 itself lacks."
  "miniforge-check-timed-out")

(def ^{:stratum 0} escaped-exit
  "What `bounded-script` exits with when a process the check started still runs after the sweep."
  125)

(def ^{:stratum 0} escaped-marker
  "The last line `bounded-script` writes to stderr when a process the check started escaped, which a check exiting
   125 itself lacks."
  "miniforge-check-escaped")

(def ^{:stratum 0} unsupported-exit
  "What `bounded-script` exits with, running nothing, when the image lacks a program it needs or /proc."
  126)

(def ^{:stratum 0} unsupported-marker
  "The last line `bounded-script` writes to stderr when it ran nothing for want of a program, which a check exiting
   126 itself lacks."
  "miniforge-check-unsupported")

(def ^{:stratum 0} unanswered-marker
  "What `http-script` writes when the connection was refused or closed, or answered with no HTTP status line."
  "miniforge-check-unanswered")

(def ^{:stratum 0} status-pattern "A status code as `http-script` writes it." #"[1-5][0-9]{2}")

(def ^{:stratum 0} pod-kinds "The check kinds that run in a check pod of their own." #{:check/http})

(def ^{:stratum 0} tag-variable
  "The environment variable that carries a check's token to every process the check starts."
  "MINIFORGE_CHECK")

(def ^{:stratum 0} headless-ip "A headless Service's cluster IP: it has no address to connect to." "None")

(defn ^{:stratum 0} seconds
  "`ms` as decimal seconds for `sleep`, in ASCII digits whatever the locale."
  [ms]
  (str (quot ms 1000) "." (subs (str (+ 1000 (rem ms 1000))) 1)))

(defn ^{:stratum 0} whole-seconds
  "`ms` rounded up to whole seconds, at least 1, in ASCII digits."
  [ms]
  (str (max 1 (quot (+ ms 999) 1000))))

(defn- ^{:stratum 0} probe-failed
  "An HTTP check pod that ended other than as `http-script` ends."
  [ended]
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/check-probe-failed
                       (msg/t :anomalies.agent-environment-kubernetes/check-probe-failed)
                       (select-keys ended [:pod/exit-code :pod/reason])))

(defn- ^{:stratum 0} unsupported [check]
  (anomaly/sub-anomaly :unsupported :anomalies.agent-environment-kubernetes/check-unsupported
                       (msg/t :anomalies.agent-environment-kubernetes/check-unsupported)
                       (select-keys check [:check/name :check/kind :check/service])))

(defn- ^{:stratum 0} cluster-ip
  "`service`'s type and cluster IP in `placed`'s namespace as `type/ip`: blank when there is no such Service, the IP
   `None` when it is headless and blank for an ExternalName; the read's anomaly, never marked, since nothing ran."
  [run placed service]
  (let [read (run ["get" "service" service "-n" (:target/namespace placed) "-o" "jsonpath={.spec.type}/{.spec.clusterIP}"
                   "--ignore-not-found=true"] nil)]
    (if (cluster/ok? read) (str/trim (str (:kubectl/out read))) (cluster/unreadable read))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call-ms
  "How long one call running `check` for `timeout-ms` may take: that timeout and the settings' grace, and for a
   check run in a pod of its own, the time that pod has to start."
  [settings check timeout-ms]
  (cond-> (+ timeout-ms (:kubernetes/check-grace-ms settings))
    (contains? pod-kinds (:check/kind check)) (+ (:kubernetes/check-start-ms settings))))

(def ^{:stratum 1} bounded-script
  "Run the check, $2 on, in a session of its own, so it leads one process
   group with every process it starts, and kill that group after $1
   seconds, or once the check itself exits, so no process it left behind
   holds the output streams open. Exit with the check's status, or write
   `timed-out-marker` to stderr on a line of its own and exit
   `timed-out-exit` once the watchdog killed the group. $1 has a fraction,
   as `seconds` writes it. First, when `setsid`, `tr`, `grep`, `cat` or
   `sleep` is missing or /proc cannot be read, write `unsupported-marker`
   on a line of its own and exit `unsupported-exit`, running nothing. The
   watchdog counts the whole seconds down one `sleep 1` at a time, then
   sleeps the fraction, each sleep started in the background and waited
   for. A cancel interrupts that wait, and the watchdog's trap kills and
   reaps its sleep before it exits, so a cancel stops it at once and leaves
   no sleep to become a zombie under the keep-alive, which does not reap.
   The sleep's pid is cleared once its wait returns. A cancel between
   starting a sleep and noting its pid leaves that sleep, which ends within
   a second; one after the wait reaped the sleep but before its pid is
   cleared signals a pid just freed, which the kernel hands out again only
   after every other. Once the countdown ends it ignores cancelling before
   it kills the group, so a timeout is always reported. A cancel that lands
   before that comes only after the check exited by itself, so the check's
   own status is the right answer. A check that has not yet made its
   session has no group, so the group kill fails and the watchdog kills the
   launcher's pid instead; either kill exits 0, so the timeout is reported.
   Should the launcher make its session between the two kills and start
   processes, the group kill after `wait` stops them. `$c` is `$!` from
   this shell, so it is never 0, 1, -1 or the shell's own pid. The check
   runs with `tag-variable` set to a token, this shell's pid and a fresh
   UUID, so no two running checks share one; every process it starts
   inherits it, including one that leaves the session, unless it clears its
   environment. This shell and the watchdog do not carry it. After each
   group kill, in the watchdog and after `wait`, a sweep kills every
   process whose environment, split on NUL, holds the exact line of the
   token. It never signals 0, 1, this shell or a pid that is not a number,
   and skips a process whose environment cannot be read. The shell then
   waits up to a second for each tagged process to be gone or a zombie; if
   one still runs, it writes `escaped-marker` on a line of its own and
   exits `escaped-exit`, never reporting a timeout. A process that both
   leaves the session and clears its environment is not found, and a pid
   can be reused between the read and the kill, as in the provider's
   cancel. The shell's own notices go to /dev/null and the watchdog holds
   no output stream, so kubectl exec returns as soon as the check ends."
  (str "s=$1; shift; exec 3>&2 2>/dev/null; u=; "
       "for b in setsid tr grep cat sleep; do command -v \"$b\" >/dev/null || u=1; done; [ -r /proc/self/environ ] && "
       "[ -z \"$u\" ] || { echo >&3; echo " unsupported-marker " >&3; exit " unsupported-exit "; }; "
       "t=$$-$(cat /proc/sys/kernel/random/uuid); "
       "e() { for p in /proc/[0-9]*; do p=${p#/proc/}; case $p in *[!0-9]*|0|1|$$) continue;; esac; "
       "tr '\\000' '\\n' < \"/proc/$p/environ\" | grep -qxF \"" tag-variable "=$t\" && echo \"$p\"; done; }; "
       "k() { for p in $(e); do kill -KILL \"$p\"; done; }; "
       "a() { for p in $(e); do v=$(cat \"/proc/$p/stat\") || continue; set -- ${v##*) }; "
       "[ \"$1\" = Z ] || [ \"$1\" = X ] || return 0; done; return 1; }; "
       tag-variable "=$t setsid \"$@\" 2>&3 3>&- & c=$!; "
       "( z=; trap '[ -n \"$z\" ] && kill \"$z\" && wait \"$z\"; exit 143' TERM; n=${s%.*}; "
       "while [ \"$n\" -gt 0 ]; do sleep 1 & z=$!; wait \"$z\"; z=; n=$((n-1)); done; "
       "sleep \"0.${s#*.}\" & z=$!; wait \"$z\"; z=; "
       "trap '' TERM; kill -KILL -\"$c\" 2>/dev/null || kill -KILL \"$c\"; f=$?; k; exit $f ) >/dev/null 3>&- & w=$!; "
       "wait \"$c\"; r=$?; kill -KILL -\"$c\"; k; kill \"$w\"; wait \"$w\"; f=$?; i=0; "
       "while a; do [ \"$i\" -lt 10 ] || { echo >&3; echo " escaped-marker " >&3; exit " escaped-exit "; }; "
       "sleep 0.1; i=$((i+1)); done; "
       "if [ \"$f\" = 0 ]; then echo >&3; echo " timed-out-marker " >&3; exit " timed-out-exit "; fi; exit $r"))

(defn ^{:stratum 1} result
  "A check's result from its exec: `check-unsupported` once `bounded-script`
   reported running nothing for want of a program; escaped, and not timed
   out, once it reported a process it could not stop; timed out once it
   reported stopping the check; else the command's exit, which a TCP check
   reads as whether it connected; or the exec's anomaly, marked as one whose
   end was unseen when it was."
  [check exec]
  (let [named {:result/check (:check/name check)}
        exit (:kubectl/exit exec)
        marker (last (str/split-lines (str (:kubectl/err exec))))]
    (cond
      (anomaly/anomaly? exec) (cluster/marked-if-unseen exec)
      (and (= unsupported-exit exit) (= unsupported-marker marker)) (unsupported check)
      (and (= escaped-exit exit) (= escaped-marker marker)) (assoc named :result/timed-out? false :result/escaped? true)
      (and (= timed-out-exit exit) (= timed-out-marker marker)) (assoc named :result/timed-out? true)
      (= :check/tcp (:check/kind check)) (assoc named :result/connected? (zero? exit))
      :else (assoc named :result/exit-code exit))))

(def ^{:stratum 1} http-script
  "Send one HTTP/1.0 GET for path $4 with Host $5 to address $2 port $3,
   and write how it went to the termination log: the status code once the
   first response line is an HTTP/1.0 or 1.1 status line; else
   `timed-out-marker` when nothing came back within $1 whole seconds; else
   `unanswered-marker`, the connection refused or closed, or answered with
   no status line. Without `nc`, `mkfifo`, `sleep` or `head` it sends
   nothing and writes `unsupported-marker`. `nc` writes into a FIFO in
   /tmp, `head` reads its first line, and `nc` is killed as soon as `head`
   returns, so a server holding its connection open after the status line
   does not hold the check; a watchdog kills `nc` after $1 seconds. The
   FIFO is opened and read only in the command substitution that runs
   `head`: the shell's own open or `read` of it ends early whenever a
   background process exits. It exits 0 once it has written, and 1, having
   written nothing, when it cannot make the FIFO; any other end is the
   pod's. No argument is part of the script, and nothing follows a
   redirect: one request to one address."
  (str "m=/dev/termination-log; f=/tmp/response; for b in nc mkfifo sleep head; do command -v \"$b\" >/dev/null || "
       "{ printf %s " unsupported-marker " > $m; exit 0; }; done; mkfifo \"$f\" || exit 1; "
       "printf 'GET %s HTTP/1.0\\r\\nHost: %s\\r\\nConnection: close\\r\\n\\r\\n' \"$4\" \"$5\" | "
       "nc \"$2\" \"$3\" > \"$f\" & p=$!; ( sleep \"$1\"; kill -KILL \"$p\" ) & w=$!; l=$(head -n 1 < \"$f\"); "
       "kill -KILL \"$p\" \"$w\" 2>/dev/null; wait \"$p\"; x=$?; r=$(printf '\\r'); l=${l%\"$r\"}; "
       "case $l in 'HTTP/1.'[01]' '[1-5][0-9][0-9]|'HTTP/1.'[01]' '[1-5][0-9][0-9]' '*) "
       "c=${l#* }; printf %s \"${c%% *}\" > $m;; "
       "*) if [ -z \"$l\" ] && [ \"$x\" = 137 ]; then printf %s " timed-out-marker " > $m; "
       "else printf %s " unanswered-marker " > $m; fi;; esac"))

(defn ^{:stratum 1} http-result
  "An HTTP check's result from how its pod ended: the status `http-script`
   wrote; not connected, timed out or `check-unsupported` as it wrote;
   `check-probe-failed` for any other end; or the pod's anomaly as it is."
  [check ended]
  (let [named {:result/check (:check/name check)}
        message (:pod/message ended)]
    (cond
      (anomaly/anomaly? ended) ended
      (:pod/timed-out? ended) (assoc named :result/timed-out? true)
      (not= 0 (:pod/exit-code ended)) (probe-failed ended)
      (re-matches status-pattern message) (assoc named :result/status (parse-long message))
      (= unanswered-marker message) (assoc named :result/connected? false)
      (= timed-out-marker message) (assoc named :result/timed-out? true)
      (= unsupported-marker message) (unsupported check)
      :else (probe-failed ended))))

(defn- ^{:stratum 1} reached
  "`(on-ip ip)` with `check`'s Service's cluster IP, read from the API. A Service that does not exist has not
   connected, and nothing runs; a headless or ExternalName Service has no IP to reach."
  [run placed check on-ip]
  (let [service (cluster-ip run placed (:check/service check))
        ip (when (string? service) (second (str/split service #"/" 2)))]
    (cond
      (anomaly/anomaly? service) service
      (str/blank? service) {:result/check (:check/name check) :result/connected? false}
      (contains? #{nil "" headless-ip} ip) (unsupported check)
      :else (on-ip ip))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ran
  "Run `check` through `run` for `timeout-ms`: a command or TCP check in the workload container of `placed`, the
   target with its namespace UID, under `bounded-script`; an HTTP check in a check pod of its own. A TCP or HTTP
   check on a Service that does not exist has not connected, and runs nothing. Image checks, and TCP or HTTP checks
   on a headless or ExternalName Service, are not supported."
  [settings run placed check timeout-ms]
  (let [bounded #(result check (cluster/exec run (:target/namespace placed) (manifests/pod-name (:target/uid placed))
                                             (into ["sh" "-c" bounded-script "sh" (seconds timeout-ms)] %) nil))
        port (str (:check/port check))
        wait (whole-seconds timeout-ms)
        host (str (:check/service check) ":" port)
        image (:kubernetes/check-image settings)
        probe (fn [ip]
                (let [argv ["sh" "-c" http-script "sh" wait ip port (:check/path check) host]
                      spec {:pod/image image
                            :pod/argv argv}]
                  (check-pod/ran run settings placed spec timeout-ms check-pod/system-clock)))]
    (case (:check/kind check)
      :check/command (bounded (:check/argv check))
      :check/tcp (reached run placed check #(bounded ["nc" "-z" "-n" "-w" wait % port]))
      :check/http (reached run placed check #(http-result check (probe %)))
      (unsupported check))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (seconds 100)
  :rcf)
