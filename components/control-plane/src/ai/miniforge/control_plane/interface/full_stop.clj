;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.full-stop
  "Host-only N4 authorization boundary. Never expose host ports as request data."
  (:require [ai.miniforge.control-plane.boundary.full-stop :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} authorizer
  "Bind trusted host ports to a single-argument N8 control request checker.
   read-run! resolves a UUID to independently pinned subject and envelope.
   read-approval! loads the current, independently retained :control/full-stop
   decision by action UUID. The two verifier contexts are host-selected.
   authenticate! reads the live principal, listener, MFA and session expiry.
   current-access! resolves exact owner and requester to current scoped N4
   access, with non-empty run patterns and UTC windows. clock returns Instant.
   Return evidence for immediate use or an anomaly. Never cache this result
   as a grant. It neither dispatches a command nor proves a durable stop."
  [host]
  (partial boundary/authorize! host))

(comment ::containment-only)
