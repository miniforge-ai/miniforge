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
(ns ai.miniforge.job-runner.port
  "Calls into a runner adapter: the launch is checked before the call and the
   answer after it. An adapter is foreign code, so a throw becomes an
   anomaly here. An Error and an interrupt propagate; an interrupt leaves
   the thread's interrupt flag set."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface.protocol :as protocol]
   [ai.miniforge.job-runner.refusal :as refusal]
   [ai.miniforge.job-runner.schema :as schema]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invoke [port f adapter args]
  (try+
    (apply f adapter args)
    (catch Object _
      (refusal/on-throw &throw-context
                        #(refusal/refusal :fault :anomalies.job-runner/adapter-failed
                                          {:port port :message (ex-message %)})))))

(defn- ^{:stratum 0} queued?
  "An answer naming the run the launch asked for."
  [[launch] output]
  (and (m/validate schema/Queued output) (= (:launch/run-id launch) (:job-runner/run-id output))))

(defn- ^{:stratum 0} stopped?
  [_ output]
  (and (m/validate schema/Stopped output)
       (not-any? (:job-runner/dropped output) (:job-runner/unfinished output))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resource-limits? [runner]
  (and (satisfies? protocol/ResourceLimits runner)
       (true? (invoke :resource-limits? protocol/resource-limits? runner []))))

(defn ^{:stratum 1} write-ready? [runner]
  (or (not (satisfies? protocol/WriteReadiness runner))
      (true? (invoke :write-ready? protocol/write-ready? runner []))))

(defn- ^{:stratum 1} call [port args-schema output-ok? f adapter args]
  (let [valid? (m/validate args-schema args)
        output (when valid? (invoke port f adapter args))]
    (cond
      (not valid?) (refusal/invalid args-schema args)
      (anomaly/anomaly? output) output
      (output-ok? args output) output
      :else (refusal/refusal :fault :anomalies.job-runner/invalid-adapter-output {:port port}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [runner launch]
  (call :start! [:tuple [:and schema/Launch [:fn #(not (contains? % :launch/recovery-attempt))]]] queued?
        (fn [adapter request]
          (if (and (seq (:launch/resources request)) (not (resource-limits? adapter)))
            (refusal/refusal :unsupported :anomalies.job-runner/unsupported-resource-limits {})
            (protocol/start! adapter request)))
        runner [launch]))

(defn ^{:stratum 2} recover! [runner launch]
  (call :recover! [:tuple [:and schema/Launch [:fn #(and (:launch/recovery-attempt %) (not (contains? % :launch/attempt)))]]] queued?
        (fn [adapter request]
          (cond
            (not (satisfies? protocol/RunningRecovery adapter))
            (refusal/refusal :unsupported :anomalies.job-runner/unsupported-recovery {})
            (and (seq (:launch/resources request)) (not (resource-limits? adapter)))
            (refusal/refusal :unsupported :anomalies.job-runner/unsupported-resource-limits {})
            :else (protocol/recover! adapter request)))
        runner [launch]))

(defn ^{:stratum 2} shutdown! [runner]
  (call :shutdown! [:tuple] stopped? protocol/shutdown! runner []))

(comment
  (start! (reify protocol/JobRunner (start! [_ _] {}) (shutdown! [_] {})) {}))
