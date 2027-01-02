;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.retained-publication
  "API surface class 1: uncached OPSV reads, without admission or execution authority."
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} check-interruption! []
  (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read! [ctx id]
  (check-interruption!)
  (let [directory (get-in ctx [:execution/opts :opsv/artifact-directory])
        value (cleanup/preserving-critical #(artifact/read-published directory id))]
    (check-interruption!)
    value))

(comment ::no-stale-read-after-cancellation)
