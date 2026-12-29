;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-recovery
  "Class 1. Launch a new governed workflow after the prior run was fully stopped."
  (:require [ai.miniforge.control-plane.boundary.workflow-recovery :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} launcher
  "Call with the new subject (workflow ID and digest) and authenticated actor.
   Hold exclusion for both histories, the source checkpoint and recovery approval.
   The host supplies the start controller, pin, clock, directory and stop flag,
   :authorize-start? and :retain-start! as for an ordinary fresh launch.
   :read-recovery! takes actor and new subject. Independently verify the consumed
   operator approval and return its exact :identity/recovery-of map. Supply
   :read-checkpoint! as for load-current. :safe-recovery? checks actor, subject,
   proof, source admission and checkpoint. Require trusted pre-stop provenance,
   termination, containment, workspace integrity and reconciled effects.
   :rebuild-recovery takes new claims and a fresh verified source checkpoint.
   Return admitted :workflow/spec and :workflow/intent maps and a :machine map.
   :clean-recovery? validates claims, selection and machine. Check the complete
   state and exclude credentials, handles, grants, leases and pending commands.
   :consume-recovery-start! takes actor, new subject and selection. Atomically
   recheck and consume separate start permission. Require true for all checks.
   :prepare-recovery! takes new owner, claims, snapshots and clean machine.
   Return a synchronous handoff enforcing live grants and a fresh capsule.
   Never wait on workload completion. Reconcile any uncertain outcome."
  [host]
  (partial boundary/launch! host))

(comment ::qualified-recovery)
