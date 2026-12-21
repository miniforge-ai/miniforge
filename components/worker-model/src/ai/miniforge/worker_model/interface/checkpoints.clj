;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.interface.checkpoints
  "API surface class 1. Trusted fresh-worker continuation admission."
  (:require [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint :as checkpoint]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Checkpoint
  "The source worker, a committed workflow checkpoint reference, and immutable
   artifact IDs and content digests. The content-hash of the whole value is
   the candidate digest that the independent verifier accepts."
  checkpoint/Checkpoint)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} prepare-continuation!
  "Prepare a fresh start under the same logical task, after verified deletion
   of the source lease and reconciliation of its task's governed effects.

   The trusted supervisor supplies the pinned environment controller and
   :read-accepted! (source binding -> independently confirmed acceptance proof
   from durable history, nil or anomaly). The proof uses the existing acceptance
   receipt fields :proof/receipt-id, :proof/sha256, :proof/run-id,
   :proof/candidate-hash and :proof/decision. :read-checkpoint! (reference ->
   independently inspected committed reference or anomaly), :read-artifact-digest!
   (source binding and artifact UUID -> verified digest of the immutable
   source-owned artifact record, or anomaly).
   :read-effects! takes the source binding and returns the complete inventory
   of all governed effects for its task from pinned stores, or an anomaly
   if any store is unavailable. For both unsettled and terminal effects,
   :reconcile! takes an effect ID and returns its owner-confirmed terminal
   record or an anomaly. Confirm terminal bytes without another provider probe. The worker supplies none
   of these ports. Call after fencing source effect admission and reserving the
   destination attempt. The supervisor verifies/restores the named immutable
   artifacts and checkpoint, then starts this exact submission using worker/start!.
   This call does not restore files, launch a worker or accept a candidate."
  [ports acting candidate submission]
  (if (and (m/validate checkpoint/Ports ports)
           (m/validate tenancy/ActingContext acting)
           (m/validate Checkpoint candidate)
           (m/validate worker/Submission submission))
    (checkpoint/prepare! ports acting candidate submission)
    (binding/refused :invalid-input :anomalies.worker-model/invalid-request)))

(comment (prepare-continuation! nil nil nil nil))
