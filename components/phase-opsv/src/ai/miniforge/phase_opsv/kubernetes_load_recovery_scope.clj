;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-recovery-scope
  (:require [ai.miniforge.phase-opsv.kubernetes-load-cleanup :as cleanup]
            [ai.miniforge.phase-opsv.kubernetes-load-stop :as stop]
            [ai.miniforge.phase-opsv.kubernetes-owned-load-proposal :as load]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} operations
  {:stop-load [stop/request stop/ready?]
   :cleanup-load [cleanup/request cleanup/ready?]})

(defn ^{:stratum 0} targets? [proposal plan owned]
  (= (load/resources plan owned) (get-in proposal [:opsv/experiment :opsv/resources])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ready? [operation input plan owned]
  (when-let [[_ permitted?] (get operations operation)]
    (permitted? input plan owned)))

(defn ^{:stratum 1} request [operation owned]
  (when-let [[build] (get operations operation)]
    (build owned)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} matches? [proposal plan owned]
  (let [scope (:opsv/experiment proposal)
        operation (:opsv/operation scope)
        input {:effect/id (:effect/id proposal)}]
    (and (= :effect/load-test (:effect/class proposal))
         (targets? proposal plan owned)
         (ready? operation input plan owned)
         (= (request operation owned) (:kubernetes/request proposal)))))

(comment ::reuse-canonical-request-factories-for-current-uid-revision-and-quiescence-admission)
