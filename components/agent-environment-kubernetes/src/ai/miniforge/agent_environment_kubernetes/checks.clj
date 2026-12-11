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
  "Readiness checks as commands in the environment's workload container. Each
   runs under `bounded-script`, which stops the check and every process it
   started at the check's timeout, so a check is reported timed out only once
   it was stopped. Two limits remain: a process that both leaves the check's
   session and clears its environment is not found, and a pid can be reused
   between reading it and killing it, as in the provider's cancel. A TCP check
   connects to its Service's cluster IP, read from the API, never to a name
   the container resolves: the workload can write its own /etc/hosts.

   The workload image needs a POSIX `sh`, `setsid`, `tr`, `grep`, `cat`,
   `sleep` and a readable /proc, and `nc` for a TCP check. Without `sh` the
   exec cannot start, so the call ends as `exec-status-unknown`; without any
   of the others the script runs nothing and the check is
   `check-unsupported`. A TCP check without `nc` has not connected."
  (:require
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

(def ^{:stratum 0} tag-variable
  "The environment variable that carries a check's token to every process the check starts."
  "MINIFORGE_CHECK")

(def ^{:stratum 0} headless-ip "A headless Service's cluster IP: it has no address to connect to." "None")

(defn ^{:stratum 0} seconds
  "`ms` as decimal seconds for `sleep`, in ASCII digits whatever the locale."
  [ms]
  (str (quot ms 1000) "." (subs (str (+ 1000 (rem ms 1000))) 1)))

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

(defn- ^{:stratum 1} tcp-ran
  "`check` through `bounded`, its runner: `nc -z` against its Service's cluster IP. A Service that does not exist has
   not connected, and nothing runs; a headless or ExternalName Service has no IP to connect to."
  [run placed check timeout-ms bounded]
  (let [service (cluster-ip run placed (:check/service check))
        ip (when (string? service) (second (str/split service #"/" 2)))
        wait-seconds (str (max 1 (quot (+ timeout-ms 999) 1000)))]
    (cond
      (anomaly/anomaly? service) service
      (str/blank? service) {:result/check (:check/name check) :result/connected? false}
      (contains? #{nil "" headless-ip} ip) (unsupported check)
      :else (bounded ["nc" "-z" "-n" "-w" wait-seconds ip (str (:check/port check))]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ran
  "Run `check` through `run` in the workload container of `placed`, the target with its namespace UID, under
   `bounded-script` for `timeout-ms`. A TCP check on a Service that does not exist has not connected, and runs
   nothing. HTTP and image checks, and TCP checks on a headless or ExternalName Service, are not supported."
  [run placed check timeout-ms]
  (let [bounded #(result check (cluster/exec run (:target/namespace placed) (manifests/pod-name (:target/uid placed))
                                             (into ["sh" "-c" bounded-script "sh" (seconds timeout-ms)] %) nil))]
    (case (:check/kind check)
      :check/command (bounded (:check/argv check))
      :check/tcp (tcp-ran run placed check timeout-ms bounded)
      (unsupported check))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (seconds 100)
  :rcf)
