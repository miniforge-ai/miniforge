;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.interface.checkpoint-artifacts
  "API surface class 1. Restore material through the accepted artifact read boundary."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint.artifact-access :as access]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read! access/read!)

(def ^{:stratum 0} Ports access/Ports)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} digest-reader
  "Build the continuation gate's source-bound artifact digest reader."
  [target ports acting candidate]
  (fn [source id]
    (if (= source (:checkpoint/source candidate))
      (anomaly/let-ok [read (read! target ports acting candidate id)]
        (:accepted/candidate-hash read))
      (binding/refused :unauthorized :anomalies.worker-model/checkpoint-material-mismatch))))

(comment (read! nil nil nil nil nil))
