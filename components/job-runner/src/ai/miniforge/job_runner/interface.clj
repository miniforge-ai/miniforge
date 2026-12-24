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
(ns ai.miniforge.job-runner.interface
  "The job runner port: runs a hosted job's workflow. `start!` queues a
   launch and `shutdown!` stops the runner; the protocol in
   `interface.protocol` states what every adapter guarantees, and
   `check-adapter` checks an adapter against it. Both calls go through the
   port, which checks the launch and the adapter's answer and turns an
   adapter's throw into an `adapter-failed` fault."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.conformance :as conformance]
   [ai.miniforge.job-runner.in-process :as in-process]
   [ai.miniforge.job-runner.in-process-config :as config]
   [ai.miniforge.job-runner.port :as port]
   [ai.miniforge.job-runner.refusal :as refusal]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private Driver
  [:map {:closed true}
   [:load-workflow fn?]
   [:run-workflow! fn?]
   [:run-limited-workflow! {:optional true} fn?]
   [:write-ready? {:optional true} fn?]
   [:recover-workflow! {:optional true} fn?]
   [:run-claimed-workflow! {:optional true} fn?]
   [:with-run! {:optional true} fn?]])

(defn ^{:stratum 0} resource-limits?
  "True when the runner can enforce explicitly requested resource limits."
  [runner]
  (port/resource-limits? runner))

(defn ^{:stratum 0} write-ready?
  "True when the runner confirms any required write stores."
  [runner]
  (port/write-ready? runner))

(defn ^{:stratum 0} start!
  "Queue `launch` on `runner`: `{:job-runner/run-id id}`, or an anomaly. An
   invalid launch is `invalid-input` and never reaches the adapter."
  [runner launch]
  (port/start! runner launch))

(defn ^{:stratum 0} recover!
  "Queue recovery of a running job without advancing its attempt."
  [runner launch]
  (port/recover! runner launch))

(defn ^{:stratum 0} shutdown!
  "Stop `runner`: `{:job-runner/dropped ids :job-runner/unfinished ids}`,
   or an anomaly."
  [runner]
  (port/shutdown! runner))

(defn ^{:stratum 0} check-adapter
  "Every conformance check against the runner `harness` builds, as a vector
   of `{:check/id kw :check/passed? b :check/expected x :check/actual y}`;
   the adapter conforms when every check passed. `harness` is `{:build f
   :concurrency n :capacity c}`: `(f script)` returns a new runner whose
   workflows behave as the conformance `script` describes and whose
   `shutdown!` returns within about a second, but waits long enough for a
   run that has recorded its outcome to end; `n` runs run at once, and `c`,
   more than `n`, launches running or queued fit before a start is
   refused. A `start!` that has not answered within ten seconds fails
   `:start/answers-at-once` rather than hanging the suite."
  [harness]
  (conformance/check-adapter harness))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} in-process-runner
  "Create an adapter for trusted in-process workflows using the shipped EDN
   or an explicit EDN source. `load-workflow` receives the workflow ref.
   `run-workflow!` receives the loaded workflow, run ID, and inputs, and
   returns :completed, :failed, or :cancelled. The optional
   `:run-limited-workflow!` receives the same arguments plus the requested
   resources, enforces them for that execution, and returns the same outcome.
   An optional bounded :write-ready? probe confirms the driver's required stores.
   :run-claimed-workflow! receives the loaded workflow, run ID, inputs,
   resources and the expected admitted attempt on an initial launch.
   :recover-workflow! receives a zero-argument workflow loader, run ID,
   inputs, resources and exact attempt. Reconciliation can run before
   loading the workflow. With this port configured both initial and
   recovery execution can return :pending to leave a running attempt for
   reconciliation without a terminal outcome.
   :with-run! receives the run ID, optional recovery attempt and a thunk containing claim, execution
   and outcome; a driver may refuse ownership without calling the thunk."
  ([driver]
   (in-process-runner driver nil))
  ([driver source]
   (if (m/validate Driver driver)
     (anomaly/let-ok [settings (if (nil? source) (config/shipped) (config/settings source))]
       (in-process/runner driver settings))
     (refusal/refusal :invalid-input :anomalies.job-runner/invalid-driver {}))))

(comment
  (start! nil {})
  (check-adapter {:build (fn [_] nil) :concurrency 1 :capacity 2}))
