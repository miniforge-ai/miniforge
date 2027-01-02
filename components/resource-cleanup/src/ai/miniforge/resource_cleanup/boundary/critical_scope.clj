;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.boundary.critical-scope
  "API surface class 1: opt in only for the synchronous lifetime of this call."
  (:require [ai.miniforge.resource-cleanup.boundary.critical :as critical]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} ^ThreadLocal active (ThreadLocal.))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} preserving [operation]
  ;; No inherited or captured bindings. Only the outer call owns the marker.
  (if (.get active)
    (operation)
    (try
      (.set active true)
      (operation)
      (finally (.remove active)))))

(defn ^{:stratum 1} propagate-if-requested! [throwable]
  (when (.get active)
    (critical/propagate-critical! throwable)))

(comment (preserving (constantly nil)))
