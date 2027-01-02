;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.full-stop-failure
  "Classify the original throwable before reading structured data."
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} interrupted-or-throw! [throwable]
  ;; An interrupt must not hide a deeper Error. The dispatcher defers the flag
  ;; until it has submitted every remaining containment action.
  (when-let [fatal (cleanup/find-cause #(instance? Error %) throwable)]
    (cleanup/propagate! fatal))
  (instance? InterruptedException (cleanup/fatal-cause throwable)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} restore-interrupt! [throwable]
  (when (interrupted-or-throw! throwable)
    (.interrupt (Thread/currentThread))
    true))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attempt!
  "Keep a failed call uncertain. Only an interruption selects the alternate outcome."
  ([operation fallback] (attempt! operation fallback fallback))
  ([operation fallback interrupted]
   (cleanup/on-failure! operation
                        (fn [cause]
                          (if (restore-interrupt! cause) (interrupted) (fallback))))))

(comment (restore-interrupt! nil))
