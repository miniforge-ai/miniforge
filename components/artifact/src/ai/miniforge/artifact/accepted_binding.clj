;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.accepted-binding
  "Schemas and correlated authorization and acceptance bindings."
  (:require [ai.miniforge.artifact.candidate :as candidate]
            [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Ports
  [:map {:closed true}
   [:authorize! fn?]
   [:read-acceptance! fn?]])

(def ^{:stratum 0} Request
  [:map {:closed true}
   [:artifact/id :uuid]
   [:candidate/scope candidate/Scope]
   [:access/reader-id :uuid]
   [:access/reader-tenant-id :uuid]])

(def ^{:stratum 0} PolicyRevision [:re #"\A[\x21-\x7E]{1,256}\z"])

(defn ^{:stratum 0} same-tenant? [request]
  (= (:access/reader-tenant-id request) (get-in request [:candidate/scope :tenant/id])))

(defn ^{:stratum 0} inspection-access [request permit]
  (merge (select-keys request [:artifact/id :candidate/scope])
         (select-keys permit [:access/at :access/allowed-labels])))

(defn ^{:stratum 0} acceptance-binding [request permit digest]
  (assoc (select-keys request [:artifact/id :candidate/scope])
         :proof/candidate-hash digest :proof/policy-revision (:access/policy-revision permit)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Proof
  [:map {:closed true}
   [:proof/receipt-id :uuid]
   [:proof/run-id :uuid]
   [:proof/control-id :uuid]
   [:proof/sha256 candidate/Sha256]
   [:proof/candidate-hash candidate/Sha256]
   [:proof/policy-revision PolicyRevision]
   [:proof/decision [:= :approve]]])

(def ^{:stratum 1} Permit
  [:map {:closed true}
   [:access/request Request]
   [:access/allowed-labels [:set :keyword]]
   [:access/at candidate/InstantValue]
   [:access/policy-revision PolicyRevision]])

(defn ^{:stratum 1} still-permitted? [request record before after]
  (and (= (:access/policy-revision before) (:access/policy-revision after))
       (not (.isBefore ^Instant (:access/at after) ^Instant (:access/at before)))
       (candidate/permitted? record (inspection-access request after))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirmed-proof? [binding answer]
  (let [{:acceptance/keys [proof] returned :acceptance/binding} answer]
    (and (= binding returned)
         (m/validate Proof proof)
         (= (get-in binding [:candidate/scope :run/id]) (:proof/run-id proof))
         (= (:proof/candidate-hash binding) (:proof/candidate-hash proof))
         (= (:proof/policy-revision binding) (:proof/policy-revision proof)))))
