;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-forward
  "Share final launch admission and defer interruption through transaction cleanup."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-execution :as execution]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} preflight! [prepare! interrupted? ctx input record dispatch]
  (try+
    (prepare! ctx input record dispatch)
    (catch InterruptedException _ (vreset! interrupted? true) nil)
    (catch exceptions/nonfatal? _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit! [prepare! refused interrupted? permit! ctx input record dispatch]
  (let [launch! (preflight! prepare! interrupted? ctx input record dispatch)]
    (if (or (handoff/defer-interruption! interrupted?) (not (fn? launch!)))
      (refused)
      (try+ (launch! (partial permit! ctx record))
        (finally (handoff/defer-interruption! interrupted?))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [operation prepare! refused runtime input]
  (let [interrupted? (volatile! false)
        permit! (partial dispatch/launch-if-current! runtime)
        kind (assoc operation :native (partial submit! prepare! refused interrupted? permit!))]
    (try+
      (execution/execute-forward! kind runtime input)
      (finally (when @interrupted? (.interrupt (Thread/currentThread)))))))

(comment ::observe-after-launch-permit)
