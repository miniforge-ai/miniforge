;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.record-cleanup
  "Report an unconfirmed worker shutdown even when the record exchange also fails."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [get-thrown-object throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unreaped-peer [value]
  (when (= :anomalies.file-durability/unreaped-peer (:anomaly/subtype value)) value))

(defn- ^{:stratum 0} exchange-failure [path result primary]
  (cond
    (anomaly/anomaly? result) result
    (anomaly/anomaly? primary) primary
    :else (boundary/io-failure :record-operation path)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cleanup-refusal [result primary ^Throwable failure]
  (or (when (anomaly/anomaly? result) (unreaped-peer primary))
      (some (comp unreaped-peer get-thrown-object) (.getSuppressed failure))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} finish! [path operation release]
  (let [result (volatile! nil)]
    (try+
      (cleanup/finish! (comp (partial vreset! result) operation) release)
      @result
      (catch Object primary
        (let [failure (:throwable &throw-context)
              observed @result
              refusal (when-not (cleanup/fatal-cause failure)
                        (cleanup-refusal observed primary failure))]
          (when-not refusal (throw+))
          (assoc-in refusal [:anomaly/data :durability/exchange-failure]
                    (exchange-failure path observed primary)))))))

(comment (finish! nil (constantly nil) (constantly nil)))
