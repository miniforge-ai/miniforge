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
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-exec
  "Run a command in a capsule Pod with `kubectl exec`, in the caller's
   `:workdir` when it names one. The caller's `:timeout-ms` bounds it in the
   Pod, from when the call starts, and bounds `kubectl` on the host a little
   later; output past `subprocess/max-captured-bytes` stops it."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.subprocess.interface :as subprocess]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-deadline-host-ms
  "The host's bound on `kubectl exec` when the caller sets no deadline. The
   capped transport needs one; a week outlasts any command run unbounded."
  (* 7 24 60 60 1000))

(def ^{:stratum 0} run-in-workdir
  "POSIX sh, run as `sh -c <script> sh <workdir> <argv>`: the argv in the
   workdir, and exit 1 without running it when the workdir is missing.
   `kubectl exec` has no flag for it, unlike `podman exec -w`."
  "cd \"$1\" || exit 1; shift; exec \"$@\"")

(def ^{:stratum 0 :private true} failure-messages
  "Message for each reason the transport ends a call without a result."
  {:deadline :kubernetes/exec-deadline
   :incomplete-output :kubernetes/exec-deadline
   :output-limit :kubernetes/exec-output-limit
   :interrupted :kubernetes/exec-interrupted})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} exec-argv
  "The `kubectl exec` argv for `command` in the pod's task container, in
   `workdir` (`run-in-workdir`), or in the container's working directory
   when it is nil. It names the container rather than rely on the pod's
   default-container annotation, since the pod also runs the session
   writer."
  [kubectl namespace pod-name timeout-ms workdir command]
  (let [argv (cond->> (env-deadline/command-argv command)
               (some? workdir) (into ["sh" "-c" run-in-workdir "sh" (str workdir)]))]
    (-> [kubectl "exec" pod-name "-n" namespace "-c" "task"]
        (into (env-deadline/stdin-args timeout-ms))
        (conj "--")
        (into (env-deadline/supervised-argv timeout-ms argv)))))

(defn ^{:stratum 1} host-ms
  "The host's bound on `kubectl exec`: `env-deadline/host-timeout-ms`,
   which ends `env-deadline/host-grace-ms` after the command's deadline,
   or `no-deadline-host-ms` when `timeout-ms` sets no deadline."
  [timeout-ms]
  (if (env-deadline/bounded? timeout-ms)
    (env-deadline/host-timeout-ms timeout-ms)
    no-deadline-host-ms))

(defn ^{:stratum 1} exec-result
  "The execute! result for the transport's `reply`. A call the transport
   ended (`:reason`) keeps its exit code and says why on stderr."
  [reply bound-ms duration-ms]
  (let [reason (:reason reply)
        params {:ms bound-ms :bytes subprocess/max-captured-bytes :reason (some-> reason name)}
        stderr (if reason
                 (messages/t (get failure-messages reason :kubernetes/exec-failed) params)
                 (:err reply))]
    (runtime-process/mark-ending
     (result/ok {:exit-code (:exit reply)
                 :stdout (:out reply)
                 :stderr stderr
                 :duration-ms duration-ms})
     reply)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exec-in-pod
  "Execute `command` in `pod-name`, in `(:workdir opts)` when given,
   bounded by `(:timeout-ms opts)` from `started` (System/nanoTime units),
   so time the caller spent first, finding the pod, comes out of the
   command's budget."
  [kubectl-path namespace pod-name command opts started]
  (let [close-at (env-deadline/call-deadline started (:timeout-ms opts))
        timeout-ms (some-> close-at env-deadline/budget-ms)
        bound-ms (host-ms timeout-ms)
        argv (exec-argv (client/executable kubectl-path) namespace pod-name timeout-ms (:workdir opts) command)
        start (System/currentTimeMillis)
        until (deadline/after-ms bound-ms)
        reply (if close-at
                (command/run-held! until close-at argv)
                (command/run! until argv))]
    (env-deadline/mark-timed-out
     (exec-result reply bound-ms (- (System/currentTimeMillis) start))
     close-at)))

(comment
  (exec-argv "kubectl" "default" "task-pod" 30000 "/workspace" "make test")
  (exec-in-pod nil "default" "task-pod" ["true"] {:timeout-ms 30000} (System/nanoTime)))
