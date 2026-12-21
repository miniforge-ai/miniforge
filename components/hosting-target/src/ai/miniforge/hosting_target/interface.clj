;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.interface
  "API surface class 1 (in-process: EDN values). The conformance suite a
   hosting target's owner runs against their target, and miniforge against
   its local adapters (docs/architecture/hosting-target-contract.md)."
  (:require
   [ai.miniforge.hosting-target.target :as target]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Target
  "The Malli schema of a target file: for each need the target meets, the
   function that opens its adapter and that function's settings."
  target/Target)
