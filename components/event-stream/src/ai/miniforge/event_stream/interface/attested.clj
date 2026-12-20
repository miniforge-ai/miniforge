;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.interface.attested
  "Trusted controller operations. Never expose the store to a workload."
  (:require [ai.miniforge.event-stream.attested :as attested]
            [ai.miniforge.event-stream.journal-storage :as storage]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} open!
  "Check a protected directory against an independent count and sequence-to-owner function."
  attested/open!)

(def ^{:stratum 0} append!
  "Validate and persist a controller draft for the supplied verified live owner."
  attested/append!)

(def ^{:stratum 0} verified?
  "Check historical evidence against an independently established owner."
  attested/verified?)

(def ^{:stratum 0} close!
  "Release exclusive ownership of the journal."
  storage/close!)

(comment ::controller-journal)
