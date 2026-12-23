;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.full-stop-failure
  "Handle thrown data at control boundaries without converting fatal errors to observations.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} nonfatal? [failure]
  (not (instance? Error failure)))

(comment (nonfatal? {}))
