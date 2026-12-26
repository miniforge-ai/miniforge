;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.interface.recovery
  "Class 1. Admission from a protected, operator-authorized terminal checkpoint."
  (:require [ai.miniforge.workflow-identity.recovery-admission :as admission]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} recover!
  "Call with qualified controller, authorization ID and authenticated actor while
   holding source history, checkpoint and recovery exclusion. The controller
   resolves :recovery-permit from ID and actor to a closed map of :authorization/id,
   :workflow/id, :workflow/identity-digest, :checkpoint/digest and :destination/id.
   Supply :read-checkpoint! as for load-current. :authorize? checks :recover,
   source claims, permit and actor. :safe-recovery? takes actor, permit, verified
   source admission and verified current checkpoint. Require a durable terminal
   fence, latest safe pre-stop state, workspace integrity, confirmed containment,
   termination, closed exposures and reconciled effects. Both checks return true.
   :consume-recovery! takes actor, permit and protected selection. Atomically
   recheck those conditions and consume authority once, returning true on success.
   A nil result or exception requires reconciliation. Success is a new signed
   identity only. Require a new attempt, clean restoration and fresh capsule and
   grants before effects. Never reactivate the source or restore its resources."
  admission/recover!)

(comment ::recovery)
