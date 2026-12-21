;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.accepted-fixtures
  (:require [ai.miniforge.artifact.interface :as artifact])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-12-18T00:00:00Z"))

(def ^{:stratum 0} expiry (Instant/parse "2026-12-19T00:00:00Z"))

(def ^{:stratum 0} labels #{:fixture/public :fixture/restricted})

(def ^{:stratum 0} policy "fixture-policy-1")

(def ^{:stratum 0} canary "synthetic retained canary")

(defn ^{:stratum 0} request []
  (let [tenant (random-uuid)]
    {:artifact/id (random-uuid) :candidate/scope {:tenant/id tenant :run/id (random-uuid)}
     :access/reader-id (random-uuid) :access/reader-tenant-id tenant}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} context [request]
  (assoc (select-keys request [:artifact/id :candidate/scope])
         :candidate/inputs [{:input/sha256 (artifact/content-digest "synthetic source") :context/labels labels}]
         :candidate/retain-until expiry))

(defn ^{:stratum 1} permit [request]
  {:access/request request :access/allowed-labels labels :access/at now :access/policy-revision policy})

(defn- ^{:stratum 1} proof [request digest]
  {:proof/receipt-id (random-uuid) :proof/control-id (random-uuid)
   :proof/run-id (get-in request [:candidate/scope :run/id])
   :proof/sha256 (artifact/content-digest "synthetic independent acceptance receipt")
   :proof/candidate-hash digest :proof/policy-revision policy :proof/decision :approve})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} acceptance [request digest]
  {:acceptance/binding (assoc (select-keys request [:artifact/id :candidate/scope])
                              :proof/candidate-hash digest :proof/policy-revision policy)
   :acceptance/proof (proof request digest)})
