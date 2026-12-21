;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.interface.apply-verification
  "API surface class 1 (internal EDN): read-only permanent policy evidence."
  (:require [ai.miniforge.phase-opsv.boundary.retained-apply-verification :as retained]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-verified-report!
  "Return the retained verification report reference pinned by an exact N10
   intent, or an anomaly. Does not approve apply, rollback, or issuance."
  retained/read!)

(comment (read-verified-report! {} {}))
