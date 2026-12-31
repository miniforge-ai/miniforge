;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.interface.generations
  "Class 1. Protected checkpoint storage under the controller's checkpoint lock."
  (:require [ai.miniforge.workflow-identity.generation :as generation]
            [ai.miniforge.workflow-identity.spec-drift :as drift]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} commit!
  "Call with qualified admission controller, authorized owner, prior selection or
   :checkpoint/absent, draft without generation, immutable files and publish!.
   Under live ownership exclusion publish! must force the files, atomically commit
   the supplied manifest, then return a fresh {:manifest :files} readback.
   Return the confirmed selection. Nil or an exception requires reconciliation.
   A pending generation blocks further writes and reads."
  generation/commit!)

(def ^{:stratum 0} load-current
  "Call with qualified admission controller, UUID and read! under the checkpoint lock.
   read! takes the protected selection and supplies {:manifest :files} from the
   authenticated physical location. Return the manifest, verified byte copies and
   selection, or nil. Never infer current execution authority from the producer."
  generation/load-current)

(def ^{:stratum 0} spec-drift
  "Diagnostic only. Under checkpoint exclusion provide the same controller, UUID
   and physical reader as load-current. Include the actual current spec bytes.
   Returns expected and actual hashes, status and protected selection only for
   an otherwise verified generation. Nil cannot establish agreement."
  drift/inspect)

(comment ::generation-selection)
