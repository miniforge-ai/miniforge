;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-retry
  "Class 1. Automatic restart of a nonterminal workflow by a successor."
  (:require [ai.miniforge.control-plane.boundary.workflow-retry :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} planner
  "Use the continuation host under checkpoint and history exclusion. Call with
   a continuation request and authenticated actor. :retain-retry! takes actor and
   plan and must acknowledge durable retention with true. No launch is authorized."
  [host]
  (partial boundary/plan! host))

(defn ^{:stratum 0} launcher
  "Call in the child under the same exclusions with independently expected run
   UUID, plan and authenticated actor. :read-retry! takes actor and UUID and must
   return the current protected plan. :consume-retry! takes actor, plan, owner and
   selection. Atomically match the stored plan and consume its resume permission
   once, returning true. Require true from the actual synchronous handoff.
   Return the confirmed owner and resume event coordinates, or an anomaly."
  [host]
  (partial boundary/retry! host))

(comment ::controller-retry)
