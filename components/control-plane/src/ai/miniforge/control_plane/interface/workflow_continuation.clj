;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-continuation
  "Class 1. Running, paused or blocked continuation in the protected controller."
  (:require [ai.miniforge.control-plane.boundary.workflow-continuation :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} resumer
  "Bind the trusted controller host. Under exclusive checkpoint and history ownership
   call with workflow UUID and identity digest in the request, optional :execution/mode
   assertion and an authenticated actor. Use the start host's :controller, :pin, :clock,
   :directory and :stop-flag. :read-history! returns independent [owner receipt] pairs
   by UUID. :read-checkpoint! loads the selected physical generation and current spec.
   :retain-drift! stores owner, signed mismatch receipt and checkpoint reference
   together on a verified spec change. Reconcile a missing acknowledgment.
   :restore takes claims, retained snapshots, manifest and verified files. It must check
   the machine and contract, strip runtime capabilities throughout and return only
   :execution/id, :execution/mode, :workflow/identity-digest, :execution/machine-snapshot,
   :execution/machine-context, :execution/machine-state, :execution/phase-results,
   :from-state, :from-phase and :skipping.
   :authorize-resume? must confirm policy, nonterminal state and reconciled effects for
   actor, claims, owner and selection. Confirm that the owner may be displaced.
   :consume-resume! durably consumes permission for actor, prior owner and selection.
   :retain-resume! commits owner, receipt
   and typed checkpoint reference together. Never parse the signed message.
   :prepare-resume! takes owner, claims and context and rechecks live grant, isolation
   and revocation before returning a synchronous handoff. Reconcile uncertain results."
  [host]
  (partial boundary/resume! host))

(comment ::protected-controller)
