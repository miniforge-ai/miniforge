;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-forward
  "Share final launch admission and defer interruption through transaction cleanup."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff :as execution]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} preflight! [prepare! interrupted? ctx input record dispatch]
  (try+
    (let [prepared (prepare! ctx input record dispatch)]
      (if (fn? prepared) prepared :load/provider-rejected))
    (catch InterruptedException _ (vreset! interrupted? true) :load/preflight-interrupted)
    (catch exceptions/nonfatal? _ :load/preflight-unavailable)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit! [prepare! refused interrupted? permit! defer! ctx input record dispatch]
  (let [launch! (preflight! prepare! interrupted? ctx input record dispatch)]
    (cond
      (handoff/defer-interruption! interrupted?) (refused :load/preflight-interrupted)
      (keyword? launch!) (refused launch!)
      :else (handoff/launch-interruptibly! launch! (partial permit! ctx record) defer! interrupted?))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [operation prepare! refused runtime input]
  (execution/execute! operation (partial submit! prepare! refused) runtime input))

(comment ::observe-after-launch-permit)
