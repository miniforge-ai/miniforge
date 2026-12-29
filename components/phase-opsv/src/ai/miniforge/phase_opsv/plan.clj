;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.plan
  "Assess the same declared inputs for a read-only preview and the PLAN phase."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.risk :as risk]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} assess
  [input]
  (let [pack (:opsv/experiment-pack input)
        criticality (:opsv/service-criticality input)
        thresholds (:opsv/risk-thresholds input)]
    (anomaly/let-ok [pack-hash (opsv/experiment-pack-hash pack)
                     risk-result (opsv/assess-risk (risk/factors pack criticality) thresholds)]
      {:opsv/experiment-pack pack
       :opsv/experiment-pack-hash pack-hash
       :opsv/risk-result risk-result})))

(comment (assess {}))
