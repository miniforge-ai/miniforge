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
(ns ai.miniforge.agent-worker.native
  "Native Claude and Codex workers on the existing llm backends. A turn runs
   the backend's own command line in the background inside the leased
   environment; the backend's own stream parser reads the native session id
   and usage. Per-kind settings live in config/agent-worker/native.edn."
  (:require
   [ai.miniforge.agent-worker.interface.protocol :as protocol]
   [ai.miniforge.agent-worker.messages :as msg]
   [ai.miniforge.agent-worker.native.governed-codex :as governed]
   [ai.miniforge.agent-worker.native.settings :as settings]
   [ai.miniforge.agent-worker.native.shell :as shell]
   [ai.miniforge.agent-worker.native.turn :as turn]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} NativeWorker [native]
  protocol/AgentWorker
  (capabilities [_] (:native/capabilities native))
  (preflight [_ handle] (turn/preflight-failures native handle))
  (start! [_ handle submission]
    (turn/launch! native handle (:submission/config submission) (:submission/binding submission) 1 (:submission/prompt submission) nil))
  (recover [_ handle submission turn text]
    (turn/recovered-launch native handle (:submission/config submission) (:submission/binding submission) turn text))
  (inspect [_ handle session] (turn/status handle session))
  (send-input! [_ handle submission session text]
    (let [read (when-not (:session/native-id session) (turn/read-stream native handle session))
          native-id (or (:session/native-id session) (:stream/native-id read))
          attempt (get-in session [:session/binding :worker/attempt])
          config (when (and native-id (not (anomaly/anomaly? read)))
                   (turn/remaining-budget native handle (:submission/config submission) attempt (:session/turn session)))]
      (cond
        (anomaly/anomaly? read) read
        (nil? native-id) (anomaly/sub-anomaly :conflict :anomalies.agent-worker/native-session-unknown
                                              (msg/t :anomalies.agent-worker/native-session-unknown) {})
        (anomaly/anomaly? config) config
        :else (turn/launch! native handle config (:submission/binding submission) (inc (:session/turn session)) text native-id))))
  (request-cancel! [_ handle session] (turn/cancel! handle session))
  (artifact-paths [_ _handle session]
    (if (:native/governed-base-url native)
      [] ;; Workload-controlled streams can contain the hosted bearer.
      (let [[dir _] (shell/split-ref (:session/process-ref session))]
        [(shell/turn-file dir "out.jsonl") (shell/turn-file dir "err.log")])))
  (usage [_ handle session]
    (let [read (turn/read-stream native handle session)]
      (let [result (if (anomaly/anomaly? read) read (:stream/usage read))]
        (if (and (:native/governed-base-url native) (anomaly/anomaly? result))
          (assoc (select-keys result [:anomaly/type :anomaly/subtype :anomaly/at])
                 :anomaly/message (msg/t :anomalies.agent-worker/hosted-usage-unavailable)
                 :anomaly/data (let [line (get-in result [:anomaly/data :stream/line])]
                                 (if (and (= :anomalies.agent-worker/stream-unparseable (anomaly/subtype result)) (pos-int? line))
                                   {:stream/line line} {})))
          result)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create
  "The native worker for `kind` (`:worker/claude` or `:worker/codex`), a
   `worker-unavailable` anomaly for a kind with no settings, or the
   `native-config-invalid` anomaly when the settings resource is invalid."
  [kind]
  (let [native (settings/for-kind kind)]
    (cond
      (anomaly/anomaly? native) native
      native (->NativeWorker native)
      :else (anomaly/sub-anomaly :unavailable :anomalies.agent-worker/worker-unavailable
                                 (msg/t :anomalies.agent-worker/worker-unavailable) {:worker kind}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-governed-codex
  "A Codex worker for the service-owned Responses gateway URL. An optional
   trusted credential supplier provides the bearer only at native launch."
  ([base-url] (create-governed-codex base-url nil))
  ([base-url credential!]
   (if (and (governed/base-url? base-url) (or (nil? credential!) (fn? credential!)))
     (anomaly/let-ok [worker (create :worker/codex)]
       (cond-> (assoc-in worker [:native :native/governed-base-url] base-url)
         credential! (assoc-in [:native :native/credential!] credential!)))
     (anomaly/sub-anomaly :invalid-input :anomalies.agent-worker/native-config-invalid
                          (msg/t :anomalies.agent-worker/native-config-invalid) {}))))

(comment ::native-worker)
