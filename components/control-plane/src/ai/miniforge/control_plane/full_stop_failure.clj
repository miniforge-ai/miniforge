;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.full-stop-failure
  "Classify the original throwable before reading structured data."
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} critical-cause [throwable]
  (or (cleanup/find-cause #(instance? Error %) throwable)
      (cleanup/fatal-cause throwable)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} interrupted-or-throw! [throwable]
  ;; Defer the flag until all remaining containment actions are submitted.
  (when-let [cause (critical-cause throwable)]
    (if (instance? Error cause) (cleanup/propagate! cause) true)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attempt!
  "Keep a failed call uncertain. Only an interruption selects the alternate outcome."
  ([operation fallback] (attempt! operation fallback fallback))
  ([operation fallback interrupted]
   (cleanup/on-failure! operation
                        (fn [cause]
                          (if (interrupted-or-throw! cause)
                            (do (.interrupt (Thread/currentThread)) (interrupted))
                            (fallback))))))

(comment (critical-cause nil))
