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
      never claimed or run. A launch whose run id is already queued or
      running is refused as `already-started`, even when the queue is full.
   2. A queued run calls its launch's `claim!` before any work, and runs the
      workflow only when the claim holds: it answers a value that is not
      nil, false or an anomaly, and does not throw.
   3. A claimed run calls `finish!` once on a terminal execution, with how it
      ended: `:completed`, `:failed` or `:cancelled`. A workflow that
      does not load, or that throws, ends `:failed` for the ordinary runner.
      A recovery-capable driver may retain an uncertain running attempt for
      another recovery pass.
   4. The workflow runs under the launch's run id, with the launch's inputs.
   5. `shutdown!` refuses new launches, drops the queued ones unclaimed,
      waits a bounded time for the rest, and names both sets. It interrupts
      no run: a taken run records its outcome whenever it ends.
   Operations return data; a refusal is an anomaly. When an adapter throws
   or answers out of shape, the port answers a fault without knowing
   whether the launch was queued; the claim, which the caller makes at the
   run's admission revision, keeps such a run from running twice.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} JobRunner
  (start! [runner launch]
    "`{:job-runner/run-id id}` once `launch` is queued; else
     `already-started`, `queue-full`, or `shut-down` after `shutdown!`.")
  (shutdown! [runner]
    "`{:job-runner/dropped ids :job-runner/unfinished ids}`, sets of run
     ids: the queued launches dropped without a claim, and the launches
     taken but not finished when the wait ended."))

(defprotocol ^{:stratum 0} ResourceLimits
  (resource-limits? [runner]
    "Return true when launches with explicit resource limits will enforce them."))

(defprotocol ^{:stratum 0} WriteReadiness
  (write-ready? [runner]
    "Confirm the runner's required write stores are available."))

(defprotocol ^{:stratum 0} RunningRecovery
  (recover! [runner launch]
    "Queue recovery of an exact running attempt, if supported. The same
     queue and run-ID exclusion as start! apply. A pending recovery does
     not publish a terminal outcome."))
