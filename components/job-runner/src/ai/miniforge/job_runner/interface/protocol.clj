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
(ns ai.miniforge.job-runner.interface.protocol
  "API surface class 1: the job runner port. A runner runs a hosted job's
   workflow and guarantees:
   1. `start!` only queues. It answers at once, and a launch it refuses is
      never claimed or run.
   2. A queued run calls its launch's `claim!` before any work, and runs the
      workflow only when the claim answers something other than an anomaly
      and does not throw.
   3. A claimed run calls `finish!` once, with how it ended: `:completed`,
      `:failed` or `:cancelled`. A workflow that does not load, or that
      throws, ended `:failed`.
   4. The workflow runs under the launch's run id, with the launch's inputs.
   5. `shutdown!` refuses new launches, drops the queued ones unclaimed,
      waits a bounded time for the rest, and names both sets.
   Operations return data; a refusal is an anomaly.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} JobRunner
  (start! [runner launch]
    "`{:job-runner/run-id id}` once `launch` is queued; else `queue-full`, or
     `shut-down` after `shutdown!`.")
  (shutdown! [runner]
    "`{:job-runner/dropped ids :job-runner/unfinished ids}`, sets of run
     ids: the queued launches dropped without a claim, and the launches
     taken but not finished when the wait ended."))
