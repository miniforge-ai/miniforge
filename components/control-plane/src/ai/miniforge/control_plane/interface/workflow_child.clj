;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-child
  "Class 1. Delegated starts in a protected workflow controller."
  (:require [ai.miniforge.control-plane.boundary.workflow-child :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} launcher
  "Call with child workflow UUID, optional mode in the request, and authenticated actor.
   Hold controller exclusion against parent changes, stop and revocation throughout.
   Use the start host's qualified controller, pin, clock, directory, authorize-start?
   and shared stop ref for each run. Never invoke from within a launch agent turn.
   :read-parent! selects a protected parent owner for actor and child UUID.
   :authorize-delegation? checks actor, pinned owner and both verified claim sets
   against current policy, the delegable grant and the exact requested work.
   :consume-child! must atomically consume both start and delegation permissions
   for actor, parent owner and signed child subject. Bind subsequent starts to that
   lineage. :retain-child-start! commits parent owner, child owner and start receipt.
   :prepare-child! takes both owners, child claims and snapshots and must enforce
   live grants, revocation and isolation through synchronous submission. Return a
   zero-argument handoff or an anomaly. Reconcile uncertainty before retrying."
  [host]
  (partial boundary/launch! host))

(comment ::protected-controller)
