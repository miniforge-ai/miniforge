;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.full-stop
  "Host-only N4 authorization boundary. Never expose host ports as request data."
  (:require [ai.miniforge.control-plane.boundary.capsule-dispatch :as dispatch]
            [ai.miniforge.control-plane.boundary.full-stop :as boundary]
            [ai.miniforge.control-plane.boundary.full-stop-fence :as fence]
            [ai.miniforge.control-plane.boundary.full-stop-request :as request]))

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

(defn ^{:stratum 0} request-recorder
  "Host only. Authenticate the action before attempting a current N3 audit.
   Supply a trusted zero-argument current stream reader. Never serialize the
   private result or return it to an operator. If publication fails, retain
   this original failure and evidence. The zero-argument retry only journals
   that request; it cannot turn failure into authorization or a successful stop."
  [host current-stream!]
  (partial request/record! host current-stream!))

(defn ^{:stratum 0} fence-controller
  "Bind trusted host resources by exact verified workflow UUID and digest.
   Each binding supplies the qualified :root and :fence-local!, a nonblocking
   admission closure taking the workflow UUID and identity digest. Never
   resolve these from the action. The private result retains separate local,
   audit and durable observations, not proof of containment or a public reply."
  [host current-stream! bindings]
  (partial fence/fence! host current-stream! bindings))

(defn ^{:stratum 0} capsule-controller
  "Host only. Extend each fence binding with :capsules keyed by pinned UUID.
   Each entry holds the signed :record, protected :current! host reader and
   :observe! provider reader, plus bounded, idempotent :quarantine-credentials!,
   :isolate-egress! and :terminate! ports. Each must enforce the supplied UID,
   generation and revision preconditions atomically, returning :submitted
   only on acceptance. Missing inventory yields :inventory-unavailable.
   After all dispatches, read Job exit evidence through the bounded ports
   described by read-job-exit! and report it separately in :containment/exits.
   Neither submission, exit evidence nor an empty inventory proves a stop."
  [host current-stream! bindings]
  (partial dispatch/dispatch! host current-stream! bindings))

(comment ::containment-only)
