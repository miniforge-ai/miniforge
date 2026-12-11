;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.verification-lineage
  "Relate a successful verdict to the measured candidate and the published policy."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [ai.miniforge.phase-opsv.verification-schema :as verification]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} kind [record]
  (get-in record [:artifact/metadata :opsv/material-kind]))

(defn- ^{:stratum 0} reference [record]
  {:artifact/id (:artifact/id record)
   :content/hash (get-in record [:artifact/metadata :content/hash])})

(defn- ^{:stratum 0} identified? [receipt]
  (and (uuid? (:verification/id receipt))
       (every? (partial m/validate opsv/PolicyHash)
               ((juxt :candidate/hash :experiment-pack/hash) receipt))))

(defn- ^{:stratum 0} passed? [record]
  (let [verdict (:artifact/content record)]
    (and (true? (:passed? verdict)) (not (anomaly/anomaly? (opsv/validate-verification verdict))))))

(defn- ^{:stratum 0} matching-policy? [policy-hash record]
  (let [policy (:artifact/content record)]
    (and (m/validate opsv/PolicyHash policy-hash)
         (not (anomaly/anomaly? (opsv/validate-operational-policy policy)))
         (= policy-hash (hash/content-hash policy)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} successful-content [policy-hash records]
  (let [{:keys [policy verification verification-measurements verification-environment]}
        (into {} (map (juxt kind identity)) records)
        receipt (:artifact/content verification-measurements)]
    (when (and (passed? verification) (identified? receipt) (matching-policy? policy-hash policy))
      (cond-> (assoc (select-keys receipt verification/correlation-keys)
                     :opsv/policy-hash policy-hash
                     :verification/published-policy (reference policy)
                     :verification/verdict (reference verification)
                     :verification/measurements (reference verification-measurements))
        verification-environment (assoc :verification/environment (reference verification-environment))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} append-report [ctx policy-hash records]
  (if-let [content (successful-content policy-hash records)]
    (conj records
          (anomaly/let-ok [prepared (reporting/prepare content)]
            (protected/record ctx :verification-lineage :opsv-verification-report
                              (:artifact/content prepared) (:artifact/metadata prepared))))
    records))

(comment (append-report {} nil []))
