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
(ns ai.miniforge.pipeline-runner.interface.backend
  "What an execution backend supplies: it runs an admitted plan and answers
   for it by the plan's run id. Only the plan crosses to a backend, as plain
   data; the backend binds it on its own side to rule fns, connectors and
   transforms, as a worker in another process would bind a plan it decoded.
   Every operation returns data: one the backend cannot do is an anomaly,
   never an exception.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} ExecutionBackend
  (submit [backend plan]
    "Start running admitted `plan`. Returns `{:execution/id <the plan's
     :plan/run-id>}`. A plan whose run id this backend already has starts
     nothing and returns the same id. A value that is not an admitted plan,
     as `pipeline-plan/encode` checks one, a plan altered after admission
     included, is an `:invalid-input` anomaly, and nothing runs.")
  (status [backend execution-id]
    "`{:execution/id id :execution/status s}`, where s is :pending,
     :executing, :completed, :partial, :failed or :cancelled; a `:not-found` anomaly
     for an id this backend was not given.")
  (await-result [backend execution-id timeout-ms]
    "The run's result, as `execute-pipeline` returns it with :execution/id
     set to the run's id, once the run ends; a `:timeout` anomaly when it
     has not ended within `timeout-ms`, and the run goes on; an
     `:unavailable` anomaly when the waiting thread is interrupted, with
     its interrupt flag set again, and the run goes on; an
     `:invalid-input` anomaly when `timeout-ms` is not a whole number of
     milliseconds, 0 or more, that fits a long; a `:not-found` anomaly
     for an unknown id.")
  (cancel [backend execution-id]
    "Ask the run to stop: no stage starts after this, and a stage already
     running finishes, as with `execute-pipeline`'s :cancelled? fn. The run
     ends :cancelled when a stage was left unstarted; when the cancel came
     during its last stages it ends :completed, as their effects did.
     Returns the status as `status` does, or a `:not-found` anomaly."))

(comment
  (satisfies? ExecutionBackend nil))
