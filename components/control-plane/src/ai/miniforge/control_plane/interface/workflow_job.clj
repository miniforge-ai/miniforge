;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-job
  "Class 1. Internal EDN handoff for a claimed first job attempt."
  (:require [ai.miniforge.control-plane.boundary.workflow-job :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} launcher
  "Bind the qualified workflow-start host to one successfully claimed job launch.
   Call with the run UUID under the deployment and storage fences. :read-claimed-job!
   must call the signed service's claimed-job with the original launch on every
   read. :read-job-spec! takes the pinned job and returns the admitted spec map.
   Keep claim reads bounded under launch exclusion. Require current job ownership,
   grant, policy and capsule checks at dispatch in :prepare-launch! and its handoff.
   Never use the job attempt counter to recover a workflow. Reconcile any uncertain
   start, including a lost acknowledgement, against the protected journal and fence."
  [host]
  (partial boundary/launch! host))

(comment ::job-launcher)
