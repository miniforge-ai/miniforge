;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-recovery-receipt
  "Check the recorded wire operation. Only live admission can prove revision freshness."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.kubernetes-load-recovery-scope :as load]
            [ai.miniforge.phase-opsv.kubernetes-recovery-effect :as identity]
            [ai.miniforge.phase-opsv.kubernetes-replica-payload :as replica]
            [ai.miniforge.phase-opsv.recovery-effect-scope :as scope]
            [ai.miniforge.schema.interface :as schema]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} patch-revision
  "The second metadata test in the canonical conditional patch."
  [:body 1 "value"])

(def ^{:stratum 0 :private true} deletion-revision
  "The resource version of the owned Pod when cleanup was authorized."
  [:body "preconditions" "resourceVersion"])

(defn- ^{:stratum 0} expected-request [operation plan observed revision]
  (case operation
    :restore-baseline (let [{:keys [resource replicas/count]} (:recovery/restore plan)]
                        (replica/request resource revision count))
    (:stop-load :cleanup-load)
    (load/request operation (assoc-in observed [:load/pod "metadata" "resourceVersion"] revision))
    nil))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} matches? [proposal plan observed]
  (let [operation (get-in proposal [:opsv/experiment :opsv/operation])
        payload (:kubernetes/request proposal)
        revision (get-in payload (if (= :cleanup-load operation) deletion-revision patch-revision))]
    (and (m/validate schema/NonBlankString revision)
         (= payload (expected-request operation plan observed revision)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} succeeded? [reference observed operation record]
  (let [proposal (:effect/proposal record)
        plan (:recovery/plan reference)]
    (and (effect/valid? record)
         (= :succeeded (:effect/state record))
         (= :granted (:effect/authority record))
         (uuid? (:effect/grant-id record))
         (identity/matches? record reference operation)
         (grant/valid-experiment-proposal? (:effect/class record) (:effect/id record) proposal)
         (= operation (get-in proposal [:opsv/experiment :opsv/operation]))
         (scope/targets-bound? proposal plan observed)
         (matches? proposal plan observed))))
