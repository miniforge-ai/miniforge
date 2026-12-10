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
  "Run a command in a capsule Pod with `kubectl exec`. The caller's
   `:timeout-ms` bounds it in the Pod (`env-deadline/supervised-argv`),
   which stops the command and its children there, and bounds `kubectl` on
   the host a little later. Output is capped a stream, as for every
   deadline-bound CLI call."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.subprocess.interface :as subprocess]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-deadline-host-ms
  "The host's bound on `kubectl exec` when the caller sets no deadline. The
   capped transport needs one; a week outlasts any command run unbounded."
  (* 7 24 60 60 1000))

(def ^{:stratum 0 :private true} failure-messages
  "Message for each reason the transport ends a call without a result."
  {:deadline :kubernetes/exec-deadline
   :incomplete-output :kubernetes/exec-deadline
   :output-limit :kubernetes/exec-output-limit
   :interrupted :kubernetes/exec-interrupted})

(defn ^{:stratum 0} exec-argv
  "argv for `kubectl exec` of `command` (a string for `sh -c`, or an argv)
   in `pod-name`, under the supervisor when `timeout-ms` sets a deadline."
  [kubectl namespace pod-name timeout-ms command]
  (into [kubectl "exec" pod-name "-n" namespace "--"]
        (env-deadline/supervised-argv timeout-ms (if (string? command)
                                                   ["sh" "-c" command]
                                                   command))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} host-ms
  "The host's bound on `kubectl exec` for a command with `timeout-ms`."
  [timeout-ms]
  (if (env-deadline/bounded? timeout-ms)
    (env-deadline/host-timeout-ms timeout-ms)
    no-deadline-host-ms))

(defn ^{:stratum 1} exec-result
  "The execute! result for the transport's `reply`. A call the transport
   ended (`:reason`) keeps its exit code and says why on stderr."
  [reply bound-ms duration-ms]
  (let [reason (:reason reply)]
    (result/ok {:exit-code (:exit reply)
                :stdout (:out reply)
                :stderr (if reason
                          (messages/t (get failure-messages reason :kubernetes/exec-failed)
                                      {:ms bound-ms
                                       :bytes subprocess/max-captured-bytes
                                       :reason (name reason)})
                          (:err reply))
                :duration-ms duration-ms})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exec-in-pod
  "Execute `command` in `pod-name`, bounded by `(:timeout-ms opts)`."
  [kubectl-path namespace pod-name command opts]
  (let [timeout-ms (:timeout-ms opts)
        bound-ms (host-ms timeout-ms)
        argv (exec-argv (client/executable kubectl-path) namespace pod-name timeout-ms command)
        start (System/currentTimeMillis)
        reply (command/run! (deadline/after-ms bound-ms) argv)]
    (exec-result reply bound-ms (- (System/currentTimeMillis) start))))
