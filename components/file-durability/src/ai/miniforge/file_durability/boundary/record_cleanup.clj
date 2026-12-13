;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.record-cleanup
  "Report an unconfirmed worker shutdown even when the record exchange also fails."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [get-thrown-object throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unreaped-peer [failure]
  (let [refusal (get-thrown-object failure)]
    (when (= :anomalies.file-durability/unreaped-peer (:anomaly/subtype refusal))
      refusal)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} finish! [path operation release]
  (try+
    (cleanup/finish! operation release)
    (catch Object primary
      (let [^Throwable failure (:throwable &throw-context)
            refusal (when-not (cleanup/fatal-cause failure)
                      (some unreaped-peer (.getSuppressed failure)))]
        (when-not refusal (throw+))
        (assoc-in refusal [:anomaly/data :durability/exchange-failure]
                  (if (anomaly/anomaly? primary) primary (boundary/io-failure :record-operation path)))))))

(comment (finish! nil (constantly nil) (constantly nil)))
