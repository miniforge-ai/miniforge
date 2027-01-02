;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.exception-policy
  "Preserve cancellation and fatal errors at OPSV adapter boundaries."
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} nonfatal? [failure]
  (not (instance? Error failure)))

(def ^{:stratum 0} propagate-critical! cleanup/propagate-critical!)

(defn ^{:stratum 0} attempt!
  "Run one operation and use the fallback only for ordinary failures."
  [operation fallback]
  (cleanup/on-failure! operation
                       (fn [failure]
                         (cleanup/propagate-critical! failure)
                         (fallback))))

(comment (propagate-critical! nil))
