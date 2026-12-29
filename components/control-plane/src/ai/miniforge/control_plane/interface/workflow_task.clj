;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-task
  "Class 1. Trusted controller only. Never install in a workload."
  (:require [ai.miniforge.control-plane.boundary.workflow-task :as task]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} acquire!
  "Request one acquisition under live ownership. Call outside other launch turns.
   Use the start host's :controller, :pin and :stop-flag, and the workflow runtime
   ports with executors in policy order. :authorize-task? checks action, task UUID
   and selection against the exact work, live grant, policy and revocation.
   :reserve! durably pins task and selection once. :acquire! synchronously hands
   those to the selected executor. :record-failure! logs owner, task and error in
   evidence. Each must confirm with true. Never wait for provider completion.
   Hold task, policy and revocation exclusions through both kinds of submission."
  [host owner task-id preference]
  (task/invoke! host owner task-id :acquire preference))

(defn ^{:stratum 0} submit!
  "After acquisition, :read-task! must independently resolve owner and task
   to the protected :selection and matching :receipt with :task-id.
   :observe! verifies fresh provider identity and containment against the pinned
   reservation and yields the canonical class. :retain! confirms durable evidence.
   :submit! consumes one grant for the task UUID, selection and receipt and
   synchronously starts work in that exact environment. Require true.
   On any unconfirmed result reconcile and contain before retrying."
  [host owner task-id]
  (task/invoke! host owner task-id :submit nil))

(comment ::guarded-task)
