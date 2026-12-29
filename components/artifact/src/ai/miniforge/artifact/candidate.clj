;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.candidate
  "Runtime-owned labels and scope for retained, unaccepted candidate content."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.core :as core]
            [ai.miniforge.artifact.publication-boundary :as boundary]
            [ai.miniforge.artifact.publication-identity :as identity]
            [clojure.set :as set])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Scope
  [:map {:closed true}
   [:tenant/id :uuid]
   [:run/id :uuid]])

(def ^{:stratum 0} Labels
  [:set {:min 1} :keyword])

(def ^{:stratum 0} Sha256 [:re #"\A[0-9a-f]{64}\z"])

(def ^{:stratum 0} InstantValue [:fn #(instance? Instant %)])

(def ^{:stratum 0} candidate-version "labeled-candidate-v1")

(defn- ^{:stratum 0} released-labels [inputs]
  (reduce set/union #{} (map :context/labels inputs)))

(defn ^{:stratum 0} denied [id]
  (boundary/failure :unauthorized :candidate/denied id))

(defn ^{:stratum 0} intact? [{:candidate/keys [sha256 payload]}]
  (= sha256 (identity/digest-with-exception-handling payload)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Input
  [:map {:closed true}
   [:input/sha256 Sha256]
   [:context/labels Labels]])

(def ^{:stratum 1} Access
  [:map {:closed true}
   [:artifact/id :uuid]
   [:candidate/scope Scope]
   [:access/allowed-labels [:set :keyword]]
   [:access/at InstantValue]])

(defn ^{:stratum 1} retained-record [context payload]
  (anomaly/let-ok [digest (identity/digest-with-exception-handling payload)]
    (core/build-artifact
     {:id (:artifact/id context) :type :manifest :version candidate-version
      :content (assoc (dissoc context :artifact/id)
                      :candidate/labels (released-labels (:candidate/inputs context))
                      :candidate/disposition :unaccepted
                      :candidate/sha256 digest
                      :candidate/payload payload)})))

(defn ^{:stratum 1} permitted? [record access]
  (let [{:candidate/keys [scope labels inputs retain-until]} record]
    (and (= scope (:candidate/scope access))
         (= labels (released-labels inputs))
         (set/subset? labels (:access/allowed-labels access))
         (.isBefore ^Instant (:access/at access) ^Instant retain-until))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Context
  [:map {:closed true}
   [:artifact/id :uuid]
   [:candidate/scope Scope]
   [:candidate/inputs [:vector {:min 1} Input]]
   [:candidate/retain-until InstantValue]])

(def ^{:stratum 2} Record
  [:map {:closed true}
   [:candidate/scope Scope]
   [:candidate/inputs [:vector {:min 1} Input]]
   [:candidate/retain-until InstantValue]
   [:candidate/labels Labels]
   [:candidate/sha256 Sha256]
   [:candidate/disposition [:= :unaccepted]]
   [:candidate/payload :any]])
