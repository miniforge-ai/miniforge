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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirm-record! [reconcile! confirmed record]
  (let [id (:effect/id record)
        state (:effect/state record)
        settled (when (or (effect/reconcilable-states state) (effect/terminal-states state))
                  (reconcile! id))]
    (cond
      (anomaly/anomaly? settled) (reduced settled)
      (and (effect/valid? settled) (= id (:effect/id settled)) (effect/terminal-states (:effect/state settled)))
      (assoc confirmed id settled)
      :else (reduced (refused)))))

(defn- ^{:stratum 1} task-effects! [read-effects! source]
  (anomaly/let-ok [records (read-effects! source)]
    (if (and (vector? records) (every? effect/valid? records)
             (= (count records) (count (set (map :effect/id records)))))
      records
      (refused))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} require-settled! [{:keys [read-effects! reconcile!]} source]
  (anomaly/let-ok [before (task-effects! read-effects! source)
                   confirmed (reduce (partial confirm-record! reconcile!) {} before)
                   after (task-effects! read-effects! source)]
    (if (= confirmed (into {} (map (juxt :effect/id identity)) after))
      (set (keys confirmed))
      (refused))))
