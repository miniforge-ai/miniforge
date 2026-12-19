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
(ns ai.miniforge.job-runner-environment.interface.cancellation
  "Opt-in hosted cancellation control callbacks."
  (:require [ai.miniforge.job-runner-environment.cancellation :as cancellation]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ports
  "Return the job-service callback pair for cancellation. The composition
   supplies the environment, hosted authority, shared durable receipt-store,
   original acknowledged receipt-store-pin and with-current-placement!.
   The receipt store must support exact entry confirmation (file ledger).
   The latter receives the service effect binding and a function of the
   exact durable attached handoff. It rechecks current policy, revision,
   ownership and attempt, and serializes the function against replacement.
   A retry can supply the same handoff after cleanup. Return nil or an
   anomaly when unavailable. Read can recover a lost receipt from the
   authority's acknowledged settled handoff and verified lease deletion,
   or complete cleanup of an already durably closing exact placement.
   With :supervised-outcome-fencing? true, atomically record the exact
   control identity and placement cancellation outcome before stopping.
   Replays reconcile cleanup without a new native stop. Read can recover
   the original admission even if the target receipt was never persisted.
   With :successor-fencing? true, with-current-placement! supplies the exact
   root job attachment; the adapter fences and stops its current attached
   successor, retaining the root job attempt in the proof.
   Other control kinds require their own adapter."
  cancellation/ports)

(comment (ports {}))
