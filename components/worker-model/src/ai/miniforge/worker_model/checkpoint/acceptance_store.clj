;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.acceptance-store
  "Create-only accepted checkpoint evidence in the pinned authority ledger."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.ledger-store.interface.protocol :as store]
            [ai.miniforge.worker-model.checkpoint.acceptance-record :as record]
            [ai.miniforge.worker-model.control-ledger :as control]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} read! [ledger source]
  (anomaly/let-ok [row (store/read-entry ledger (record/key-for source))]
    (record/checked source row)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirm! [ledger source expected]
  (anomaly/let-ok [current (read! ledger source)]
    (if (= expected current) current (record/conflict))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} remember! [ledger read-proof! candidate]
  (let [source (:checkpoint/source candidate)
        key (record/key-for source)
        existing (read! ledger source)]
    (cond
      (nil? existing) (anomaly/let-ok [accepted (record/verified! read-proof! candidate)
                                       _ (store/write-entry! ledger key nil accepted)]
                        (confirm! ledger source accepted))
      (= :anomalies.worker-model/checkpoint-acceptance-conflict (anomaly/subtype existing)) existing
      (anomaly/anomaly? existing)
      (anomaly/let-ok [accepted (record/verified! read-proof! candidate)
                       recovered (control/resume-unconfirmed-create! ledger key accepted)]
        (if recovered (confirm! ledger source accepted) existing))
      :else (record/same-candidate candidate existing))))
