;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.binding
  "V1 record bindings. The controller supplies kind, ID and owner independently of storage."
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.runtime-signing.interface.protocol :as keys]
            [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-fields {:workflow/id uuid? :workflow/identity-digest schema/digest?})

(def ^{:stratum 0} attempt-fields
  {:workflow/attempt-id uuid? :authority/fence-generation pos-int?})

(defn- ^{:stratum 0} content [kind record]
  (cond-> (dissoc record :record/binding)
    (= :evidence/bundle kind) (dissoc :evidence/content-hash :evidence/signature)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unsigned
  [{:keys [issuer custody]} owner kind id record]
  (let [key-id (keys/key-id custody)
        scope (merge run-fields attempt-fields)]
    (when (and (schema/text? issuer) (schema/text? key-id)
               (qualified-keyword? kind) (schema/text? id)
               (or (schema/closed? run-fields owner) (schema/closed? scope owner))
               (map? record) (not (record? record))
               (= owner (merge owner (select-keys record (keys scope)))))
      (merge owner
             {:binding/type :workflow-record :binding/version 1
              :binding/issuer issuer :binding/key-id key-id
              :binding/encoding :miniforge/canonical-v1 :binding/algorithm :hmac-sha256
              :binding/record-kind kind :binding/record-id id
              :binding/content-digest (seal/digest (signing/canonical-bytes (content kind record)))}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind-record
  "Seal a final controller-produced record. Refuse a record that already has a binding."
  [controller owner kind id record]
  (try
    (when (and (map? record) (not (contains? record :record/binding)))
      (when-let [value (unsigned controller owner kind id record)]
        (when-let [tag (seal/signature (:custody controller) (:binding/key-id value)
                                       (signing/canonical-bytes value))]
          (assoc record :record/binding (assoc value :binding/signature tag)))))
    (catch Exception _ nil)))

(defn ^{:stratum 2} record-valid?
  "Rebuild every field from the expected subject and content before authenticating."
  [controller owner kind id record]
  (try
    (let [received (:record/binding record)
          value (unsigned controller owner kind id record)]
      (boolean
       (and value (map? received) (not (record? received))
            (= value (dissoc received :binding/signature))
            (seal/valid? (:custody controller) (:binding/key-id value)
                         (signing/canonical-bytes value) (:binding/signature received)))))
    (catch Exception _ false)))

(comment (record-valid? {} {} :workflow/resumed "missing" {}))
