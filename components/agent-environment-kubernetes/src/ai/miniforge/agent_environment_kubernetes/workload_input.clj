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
(ns ai.miniforge.agent-environment-kubernetes.workload-input
  "Bind private application input to the live pod on an established channel."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment.interface :as env])
  (:import (java.time Duration Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} execute! [{:keys [clock open! guard! send!]} target command ^Instant until]
  (let [uid (:target/workload-uid target)
        timeout (:exec/timeout-ms command)
        remaining (.toMillis (Duration/between (clock) until))
        budget (min timeout remaining)
        refusal (env/port-anomaly :anomalies.agent-environment/environment-not-ready {})]
    (if (and (string? uid) (seq uid) (pos? budget))
      (let [run (open! budget)
            valid? #(and (not (.isInterrupted (Thread/currentThread))) (.isBefore ^Instant (clock) until))
            original? (fn [run placed]
                        (let [pod (cluster/pod-state run (:target/namespace placed) (manifests/pod-name (:target/uid placed)))]
                          (and (= uid (:pod/uid pod)) (true? (:pod/ready? pod))
                               (nil? (get-in pod [:pod/metadata :deletionTimestamp])) (valid?))))
            confirm! #(and (valid?) (true? (guard! run original?)))
            input {:confirm! confirm! :supply! (constantly (:exec/stdin command))}
            argv (into ["sh" "-c" "printf '!'; IFS= read -r ack && [ \"$ack\" = ok ] && exec \"$@\"" "gate"]
                       (:exec/argv command))
            dispatch! (fn [run placed]
                        (if (original? run placed)
                          (send! run placed argv input)
                          refusal))]
        (if (valid?) (guard! run dispatch!) refusal))
      refusal)))
