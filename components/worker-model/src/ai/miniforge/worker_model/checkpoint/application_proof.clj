;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.application-proof
  "An immutable independent assertion receipt for a checkpoint and its material."
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.worker-model.checkpoint.proof :as proof]
            [malli.core :as m])
  (:import [java.nio.charset StandardCharsets]
           [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Verdict
  [:map {:closed true}
   [:assertion/decision [:enum :approve :reject]]
   [:assertion/evidence-hash proof/Digest]])

(defn- ^{:stratum 0} stable-id [value]
  (UUID/nameUUIDFromBytes (.getBytes ^String (hash/content-hash value) StandardCharsets/UTF_8)))

(defn- ^{:stratum 0} receipt-proof [receipt digest]
  {:proof/receipt-id (:application/receipt-id receipt)
   :proof/control-id (:application/control-id receipt)
   :proof/run-id (get-in receipt [:application/checkpoint :checkpoint/source :worker/run-id])
   :proof/sha256 (hash/content-hash receipt)
   :proof/candidate-hash digest
   :proof/policy-revision (:application/policy-revision receipt)
   :proof/decision (get-in receipt [:application/verdict :assertion/decision])})

(defn ^{:stratum 0} artifact-proof [receipt binding]
  (let [{:application/keys [checkpoint policy-revision verdict]} receipt
        source (:checkpoint/source checkpoint)
        id (:artifact/id binding)
        digest (get-in checkpoint [:checkpoint/artifacts id])]
    (when (and (= :approve (:assertion/decision verdict))
               (uuid? id) (some? digest)
               (= {:artifact/id id
                   :candidate/scope {:tenant/id (:worker/tenant-id source) :run/id (:worker/run-id source)}
                   :proof/candidate-hash digest :proof/policy-revision policy-revision}
                  binding))
      {:acceptance/binding binding :acceptance/proof (receipt-proof receipt digest)})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record [candidate revision verdict]
  (when (m/validate Verdict verdict)
    {:application/checkpoint candidate
     :application/policy-revision revision
     :application/verdict verdict
     :application/control-id (stable-id [:checkpoint/application candidate revision])
     :application/receipt-id (stable-id [:checkpoint/receipt candidate revision verdict])}))

(defn ^{:stratum 1} checkpoint-proof [receipt]
  (when receipt (receipt-proof receipt (hash/content-hash (:application/checkpoint receipt)))))
