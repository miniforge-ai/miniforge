;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-forward
  "Share final launch admission and defer interruption through transaction cleanup."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff :as execution]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} preflight! [prepare! ctx input record dispatch]
  (let [prepared (prepare! ctx input record dispatch)]
    (if (fn? prepared) prepared :load/provider-rejected)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit! [prepare! refused interrupted? permit! defer! ctx input record dispatch]
  (handoff/dispatch-after-preflight! (partial preflight! prepare! ctx input record dispatch)
                                     (partial permit! ctx record) defer! interrupted? refused
                                     :load/preflight-interrupted :load/preflight-unavailable))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [operation prepare! refused runtime input]
  (execution/execute! operation (partial submit! prepare! refused) runtime input))

(comment ::observe-after-launch-permit)
