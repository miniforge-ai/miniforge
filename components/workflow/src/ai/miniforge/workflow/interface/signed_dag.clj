;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.interface.signed-dag
  "Class 1. Execute a protected, fully resolved task graph."
  (:require [ai.miniforge.workflow.boundary.signed-dag :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} execute!
  "Call with an authenticated controller host and actor. The host supplies a
   trusted logger, identity controller and thread-safe ports. :read-plan! takes
   the actor and returns the pinned :owner, :definition, :input, :branch,
   :backend, :max-parallel and final :tasks map keyed by UUID with :task/deps
   vectors. :authorize-plan? verifies actor, complete plan and signed parent
   claims against live ownership, policy, source revision and resolved edges.
   :launch-child! takes request, private data and digest-only intent. Verify
   all three under parent exclusion through the delegated launcher. Require
   each dependency in :parents to match its child UUID, branch and exact
   pushed commit in dependency order. Verify the acquired base, merge tips,
   live grants, deadlines, resources and capsule isolation. Return true only
   after confirmed handoff. :read-completion! takes request and independently
   checks lineage and history for the :owner and :receipt. :verified-result!
   verifies request, owner and receipt against retained artifacts, publication
   and branch evidence. Never expose these capabilities to a task or hold
   launch exclusion while waiting for a result."
  boundary/execute!)

(comment ::verified-dag)
