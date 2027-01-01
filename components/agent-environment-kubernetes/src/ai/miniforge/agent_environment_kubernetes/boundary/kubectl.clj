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
(ns ai.miniforge.agent-environment-kubernetes.boundary.kubectl
  "The one place kubectl runs: always with an explicit `--context`, stdin
   when given, one deadline over the whole call (cut to what is left of the
   operation's deadline when the provider set one), and at most
   `:kubernetes/max-output-bytes` kept from each output stream. A call that
   cannot start, outlives its deadline, passes the output limit or is
   interrupted becomes an anomaly, with its process tree stopped; callers
   only see data."
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.process :as process]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.anomaly.interface :as anomaly]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io IOException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} outcome-failures
  "The anomaly type and reason for each way a call can end without exiting."
  {:timed-out [:timeout :anomalies.agent-environment-kubernetes/kubectl-timeout]
   :unconfirmed [:unavailable :anomalies.agent-environment-kubernetes/exec-status-unknown]
   :overflowed [:exhausted :anomalies.agent-environment-kubernetes/output-limit-exceeded]
   :interrupted [:unavailable :anomalies.agent-environment-kubernetes/kubectl-interrupted]})

(defn ^{:stratum 0} deadline-in
  "An operation deadline `ms` from now, for `:kubernetes/deadline-nanos`."
  [ms]
  (+ (System/nanoTime) (* ms process/nanos-per-ms)))

(defn- ^{:stratum 0} call-deadline-ms
  "The command timeout, cut to what is left of `:kubernetes/deadline-nanos` when set."
  [settings]
  (let [timeout (:kubernetes/command-timeout-ms settings)
        end (:kubernetes/deadline-nanos settings)]
    (if end (min timeout (quot (- end (System/nanoTime)) process/nanos-per-ms)) timeout)))

(defn- ^{:stratum 0} deadline-passed
  "A call refused before kubectl started, because its operation's deadline had passed."
  [args]
  (anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/operation-deadline-passed
                       (msg/t :anomalies.agent-environment-kubernetes/operation-deadline-passed) {:kubectl/args args}))

(defn- ^{:stratum 0} argv
  "kubectl's arguments: the configured kubeconfig when set, always the
   configured context, the pinned server and its optional TLS hostname,
   then `args`. Both flags are needed when the kubeconfig uses a tunnel."
  [settings args]
  (let [kubeconfig (:kubernetes/kubeconfig settings)
        server (:kubernetes/server settings)
        tls-name (:kubernetes/tls-server-name settings)]
    (-> [(:kubernetes/kubectl settings)]
        (cond-> kubeconfig (into ["--kubeconfig" kubeconfig]))
        (into ["--context" (:kubernetes/context settings)])
        (cond-> server (into ["--server" server]))
        (cond-> tls-name (into ["--tls-server-name" tls-name]))
        (into args))))

(defn- ^{:stratum 0} started
  "The started kubectl process, or the unavailable anomaly when it cannot start."
  [command args guarded?]
  (try+
    (let [builder (ProcessBuilder. ^java.util.List command)]
      (when guarded?
        (.put (.environment builder) "KUBERC" "off")
        (doseq [key ["HTTP_PROXY" "HTTPS_PROXY" "NO_PROXY" "ALL_PROXY" "http_proxy" "https_proxy" "no_proxy" "all_proxy"]]
          (.remove (.environment builder) key)))
      (.start builder))
    (catch IOException e
      (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/kubectl-unavailable
                           (msg/t :anomalies.agent-environment-kubernetes/kubectl-unavailable)
                           {:kubectl/args args :exception/message (ex-message e)}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} translated
  "An exited call as `{:kubectl/exit :kubectl/out :kubectl/err}`; any other
   ending as its anomaly."
  [ended args]
  (if-let [[type reason] (get outcome-failures (:outcome ended))]
    (anomaly/sub-anomaly type reason (msg/t reason) {:kubectl/args args})
    {:kubectl/exit (:exit ended) :kubectl/out (:out ended) :kubectl/err (:err ended)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Run kubectl against the configured context: `{:kubectl/exit :kubectl/out
   :kubectl/err}`, or a timeout, output-limit, interrupted or unavailable
   anomaly. Once the operation's deadline has passed, kubectl is not
   started and the call is `operation-deadline-passed`."
  [settings args stdin]
  (let [deadline-ms (call-deadline-ms settings)
        expires (when-let [end (:kubernetes/deadline-nanos settings)]
                  (min end (deadline-in deadline-ms)))
        proc (when (pos? deadline-ms) (started (argv settings args) args (:kubernetes/disable-kuberc? settings)))
        limits {:deadline-ms deadline-ms :deadline-nanos expires
                :max-bytes (:kubernetes/max-output-bytes settings)
                :grace-ms (:kubernetes/stop-grace-ms settings)}]
    (cond
      (nil? proc) (deadline-passed args)
      (anomaly/anomaly? proc) proc
      :else (translated (process/awaited proc stdin limits) args))))
