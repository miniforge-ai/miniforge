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
(ns ai.miniforge.job-store.interface.protocol
  "API surface class 1: the job store port. A store keeps each hosted job
   run and the events that moved it, durably for a durable adapter, and
   guarantees:
   1. A submission is admitted once per scope and idempotency key: a replay
      with the same request digest returns the stored run, another digest
      is a conflict.
   2. A run changes only by an event written against the revision the
      writer read; of writers naming one revision, exactly one succeeds.
   3. The stored events replay from the admission through
      `job-run/transition` to the stored run, history hash included.
   4. A run is listed under its scope and each outer part of it. The store
      does no authorization: the caller decides who may name a scope or a run.
   Operations return data; a refusal is an anomaly.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} JobStore
  (create-run! [store submission]
    "`{:job-store/run r :job-store/created? b}`: the run admitted from
     `submission`, or the one its scope and idempotency key already hold.")
  (read-run [store run-id]
    "`{:job-store/run r :job-store/scope s}` with `:job-store/request`
     when the winning claim supplied it, or `run-not-found`.")
  (list-runs [store scope]
    "The runs listed under `scope`, oldest first by `:run/created-at`, ties
     by run id.")
  (append-event! [store run-id revision event]
    "`{:job-store/run r}` after `event`, when the run is still at
     `revision`: else `stale-revision`, or the run model's refusal.")
  (run-history [store run-id]
    "`{:job-store/admission a :job-store/events [e]}`, oldest first, once
     replayed to the stored run; else `history-broken`.")
  (uncommitted-events [store run-id]
    "History hashes of events written for the run but on no path to it:
     an append cut off before its run changed, or a lost race's."))

(defprotocol ^{:stratum 0} AdmissionLookup
  (admitted-run [store scope idempotency-key request-digest]
    "Read a committed scoped claim. Return the replay receipt, nil for no
     committed claim, or an anomaly for an incompatible digest or read fault."))
