;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.acceptance-record
  "The immutable accepted checkpoint record and its source attempt key."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.ledger-store.interface.protocol :as store]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint :as checkpoint]
            [ai.miniforge.worker-model.checkpoint.proof :as proof]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} key-for [source]
  (into [:worker-model/checkpoint-acceptance]
        ((juxt :worker/tenant-id :worker/run-id :worker/task-id :worker/attempt) source)))

(defn ^{:stratum 0} conflict []
  (binding/refused :conflict :anomalies.worker-model/checkpoint-acceptance-conflict))

(defn- ^{:stratum 0} accepted-record [candidate receipt]
  (when-let [confirmed (proof/matching candidate receipt)]
    {:checkpoint/candidate candidate :checkpoint/acceptance confirmed}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked [source {record :ledger/entry revision :ledger/revision :as row}]
  (let [{:checkpoint/keys [candidate acceptance]} record]
    (cond
      (= store/absent row) nil
      (and (= 1 revision) (m/validate checkpoint/Checkpoint candidate)
           (= source (:checkpoint/source candidate))
           (= record (accepted-record candidate acceptance))) record
      :else (conflict))))

(defn ^{:stratum 1} verified! [read-proof! candidate]
  (anomaly/let-ok [receipt (read-proof! candidate)]
    (or (accepted-record candidate receipt)
        (binding/refused :conflict :anomalies.worker-model/checkpoint-unaccepted))))

(defn ^{:stratum 1} same-candidate [candidate retained]
  (if (= candidate (:checkpoint/candidate retained)) retained (conflict)))
