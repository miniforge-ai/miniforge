;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.initial-attempt
  "Class 1. Trusted controller only. Keep host resources outside the workload."
  (:require [ai.miniforge.control-plane.boundary.initial-attempt :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} starter
  "Bind a qualified :root with independently pinned :tenant/id and :authority/root-id.
   Invoke with a fresh workflow UUID only under controller exclusion. Host :read-run!
   reloads the protected :subject and :envelope with all input bytes verified.
   :identity-verifier supplies trusted issuer and custody. :authorize-start? must check
   the subject and claims against current principal, policy and isolation. :consume-start!
   must durably consume the subject's one-time permission, even across lost replies.
   :clock returns an Instant. Return the owner or an anomaly. Reconcile any uncertain
   outcome. Journal the start and recheck authority under the launch guard before work."
  [host pin]
  (partial boundary/begin! host pin))

(comment ::controller-only)
