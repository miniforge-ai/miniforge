;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.interface.attested
  "API surface class 1. Trusted controller operations. Never expose the store to a workload."
  (:require [ai.miniforge.event-stream.attested :as attested]
            [ai.miniforge.event-stream.attested-receipt :as receipt]
            [ai.miniforge.event-stream.journal-storage :as storage]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} portable-draft?
  "Check a controller and draft against policy, canonical encoding and the full
   journal receipt size before reservation. No signature is requested.
   The final signed receipt still requires durable publication and verification."
  attested/portable-draft?)

(def ^{:stratum 0} open!
  "Check a protected directory against an independent count and sequence-to-owner function.
   Return an exclusively owned store or an anomaly. Close each accepted store."
  attested/open!)

(def ^{:stratum 0} append!
  "Under live dispatch exclusion, submit a controller draft and its verified owner.
   Return a verified durable receipt or an anomaly. Reconcile uncertain writes before retrying."
  attested/append!)

(def ^{:stratum 0} verified?
  "Check historical evidence against an independently established owner."
  receipt/verified?)

(def ^{:stratum 0} close!
  "Release exclusive ownership of the journal."
  storage/close!)

(comment ::controller-journal)
