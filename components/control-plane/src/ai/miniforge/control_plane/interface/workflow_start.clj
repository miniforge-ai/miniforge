;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-start
  "Class 1. Install only in the protected controller."
  (:require [ai.miniforge.control-plane.boundary.workflow-start :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} launcher
  "Bind a trusted host. Call with request and authenticated actor under controller exclusion.
   Supply :controller for admission with resolved spec and intent maps, :pin for tenant,
   authority ID and qualified root, :clock, :authorize-start? and :consume-start! as for
   initial ownership. :directory and :stop-flag select the protected journal directory
   and shared stop ref by UUID. :retain-start! must durably commit the owner and receipt,
   returning true only on confirmation. :prepare-launch! takes owner, claims and verified
   snapshots. It must check live grant, policy, revocation and isolation before returning
   a zero-argument synchronous handoff or an anomaly. Never wait for provider completion
   here. Reconcile uncertain outcomes. Never replay a historical receipt to launch work."
  [host]
  (partial boundary/launch! :single host))

(comment ::protected-host)
