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
   [ai.miniforge.job-runner.conformance :as conformance]
   [ai.miniforge.job-runner.port :as port]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} start!
  "Queue `launch` on `runner`: `{:job-runner/run-id id}`, or an anomaly. An
   invalid launch is `invalid-input` and never reaches the adapter."
  [runner launch]
  (port/start! runner launch))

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

(comment
  (start! nil {})
  (check-adapter {:build (fn [_] nil) :concurrency 1 :capacity 2}))
