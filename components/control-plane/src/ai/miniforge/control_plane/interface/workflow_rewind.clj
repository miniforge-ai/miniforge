;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-rewind
  "Class 1. Rewind an authenticated completed phase of a nonterminal run."
  (:require [ai.miniforge.control-plane.boundary.workflow-rewind :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} rewinder
  "Bind the qualified continuation host. Under checkpoint and history exclusion
   call with a continuation request, completed phase and authenticated actor.
   :checkpoint-location takes a UUID and returns the protected physical location.
   :authorize-rewind? verifies actor, claims, owner, selection and phase against
   current policy, terminality and reconciled effects. :consume-rewind! durably
   consumes this permission for actor, owner, selection and phase. Both return true.
   :rebuild-snapshot takes claims, manifest, verified files, phase and kept phases.
   Return only :state, :snapshot bytes and the retained :workspaces vector.
   :validate-rewind? checks claims, draft, files and target phase against the
   admitted machine and workspace history. Require the exact safe pre-phase state.
   :publish-rewind! takes prior selection, phase, signed manifest and files. Keep
   historical generations intact. Force the new generation, authenticate and
   retain its located snapshot event and return a fresh manifest and files readback.
   Report failed writes under N2 section 9. Never wait for workload completion.
   Ordinary continuation consumes its own permission before changing ownership."
  [host]
  (partial boundary/rewind! host))

(comment ::protected-rewind)
