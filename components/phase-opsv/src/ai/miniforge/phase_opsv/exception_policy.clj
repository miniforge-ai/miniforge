;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.exception-policy
  "Preserve cancellation and fatal errors at OPSV adapter boundaries."
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} nonfatal? [failure]
  (not (instance? Error failure)))

(defn ^{:stratum 0} propagate-critical! [throwable]
  (when-let [cause (or (cleanup/find-cause #(instance? Error %) throwable)
                       (cleanup/fatal-cause throwable))]
    (cleanup/propagate! cause)))

(comment (propagate-critical! nil))
