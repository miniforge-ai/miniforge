;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.artifact-model
  "Construct content-bound artifacts and attach their acknowledged references."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.verification-protection :as protection]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.phase-materials :as materials]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [ai.miniforge.phase-opsv.verification-lineage :as lineage]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} without-attempt-receipts [output]
  (let [cleared (dissoc output :opsv/phase-produced-artifact-refs)]
    (if (contains? (:anomaly/data cleared) :opsv/phase-output)
      (update-in cleared [:anomaly/data :opsv/phase-output] dissoc :opsv/phase-produced-artifact-refs)
      cleared)))

(defn ^{:stratum 0} begin-publication [output]
  (assoc output :opsv/phase-produced-artifact-refs []))

(defn ^{:stratum 0} recorded-output [output [_kind _type content-key] value]
  (assoc output content-key (:artifact/content value)))

(defn ^{:stratum 0} record [ctx output [kind type content-key]]
  (anomaly/let-ok [prepared (reporting/prepare (get output content-key))
                   prepared (if (and (contains? #{:verification :verification-measurements} kind)
                                     (contains? (:opsv/verification-protection output) content-key))
                              (protection/restore prepared (get-in output [:opsv/verification-protection content-key]))
                              prepared)]
    (protected/record ctx kind type (:artifact/content prepared) (:artifact/metadata prepared))))

(def ^{:stratum 0} snapshot-kinds [:metric-snapshot :verification-measurements])

(defn- ^{:stratum 0} append-reference [references id]
  (vec (distinct (conj references id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} snapshot-references [output]
  (vec (keep (get output :opsv/phase-artifact-ids {}) snapshot-kinds)))

(defn- ^{:stratum 1} attach-reference [output id kind]
  (-> output
      (assoc-in [:opsv/phase-artifact-ids kind] id)
      (update :opsv/phase-produced-artifact-refs append-reference id)
      (update :opsv/artifact-refs append-reference id)))

(defn ^{:stratum 1} records [ctx phase-key output]
  (let [prepared (mapv (partial record ctx output) (materials/select-materials phase-key output))]
    (if (= :opsv/verify phase-key)
      (lineage/append-report ctx (:opsv/policy-hash output) prepared)
      prepared)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirmed-output [output]
  (if (contains? output :opsv/metric-snapshot-artifact-refs)
    (assoc output :opsv/metric-snapshot-artifact-refs (snapshot-references output))
    output))

(defn ^{:stratum 2} attach [output artifact]
  (let [id (:artifact/id artifact)
        kind (get-in artifact [:artifact/metadata :opsv/material-kind])
        attached (attach-reference output id kind)]
    (if (some #{kind} snapshot-kinds)
      (assoc attached :opsv/metric-snapshot-artifact-refs (snapshot-references attached))
      attached)))

(comment
  (records {} :opsv/plan {}))
