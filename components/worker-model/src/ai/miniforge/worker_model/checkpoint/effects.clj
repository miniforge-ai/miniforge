;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.effects
  "Require a stable inventory of definitively settled governed effects."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.worker-model.binding :as binding]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (binding/refused :conflict :anomalies.worker-model/checkpoint-effects-unsettled))

(defn- ^{:stratum 0} reconcile-record! [reconcile! record]
  (when (effect/reconcilable-states (:effect/state record))
    (reconcile! (:effect/id record))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} task-effects! [read-effects! source]
  (anomaly/let-ok [records (read-effects! source)]
    (if (and (vector? records) (every? effect/valid? records)
             (= (count records) (count (set (map :effect/id records)))))
      records
      (refused))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} require-settled! [{:keys [read-effects! reconcile!]} source]
  (anomaly/let-ok [before (task-effects! read-effects! source)
                   _ (reduce (fn [_ record]
                               (let [answer (reconcile-record! reconcile! record)]
                                 (when (anomaly/anomaly? answer) (reduced answer)))) nil before)
                   after (task-effects! read-effects! source)]
    (let [ids (set (map :effect/id after))]
      (if (and (= ids (set (map :effect/id before)))
               (every? #(effect/terminal-states (:effect/state %)) after))
        ids
        (refused)))))
