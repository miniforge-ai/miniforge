;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-environment-comparison-reporting
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.native-report-publication :as publication]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.kubernetes-environment-verification :as model]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.runtime-context :as context]
            [ai.miniforge.phase-opsv.verification-drift :as drift]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} record-drift! [ctx compared]
  (if (and (get-in compared [:anomaly/data :opsv/environment-drift]) (nil? (context/stream ctx)))
    (assoc-in compared [:anomaly/data :opsv/drift-publication-failure]
              (anomaly/anomaly :unavailable (msg/ts :event/publication-failed) {}))
    (drift/record! ctx compared)))

(defn- ^{:stratum 0} drift-sensitive? [compared]
  (let [details (:anomaly/data compared)]
    (or (some? (:comparison/reason details))
        (and (= :absent (:kubernetes/resource-state details))
             (contains? details :kubernetes/expected-identity))
        (and (= :conflict (:anomaly/type compared))
             (contains? details :kubernetes/expected-uid)
             (contains? details :kubernetes/observed-identity)))))

(defn- ^{:stratum 0} retain! [ctx input admitted original observed compared material]
  (let [report (model/report (first material) input admitted original observed compared)]
    (publication/publish! ctx material report)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} comparison [compare! input original observed]
  (let [request (get-in input [:recovery/input :load :request])
        compared (compare! (:comparison/pin request) original observed)]
    (if (drift-sensitive? compared)
      (drift/comparison-mismatch compared request)
      compared)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish! [compare! ctx input admitted original observed material]
  (let [compared (comparison compare! input original observed)]
    (anomaly/let-ok [safe (reporting/protect {:comparison/result compared})]
      (let [recorded (record-drift! ctx (:comparison/result safe))]
        (retain! ctx input admitted original observed recorded material)))))

(comment ::protect-before-drift-delivery-and-retain-delivery-failures-with-comparison)
