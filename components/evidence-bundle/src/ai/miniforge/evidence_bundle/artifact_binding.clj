;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.artifact-binding
  "Bind exact binary content to its producer and canonical artifact descriptor."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.attested-wire :as wire]
            [ai.miniforge.evidence-bundle.portable-metadata :as metadata]
            [ai.miniforge.evidence-bundle.schema.domain :as domain]
            [ai.miniforge.evidence-bundle.schema.optional-key :as optional]
            [ai.miniforge.evidence-bundle.schema.validation :as validation]
            [ai.miniforge.workflow-identity.interface :as identity])
  (:import [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sha256 [^bytes content]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") content)]
    (apply str (map #(format "%02x" (bit-and 255 %)) digest))))

(def ^{:stratum 0} descriptor-schema
  {:artifact/id uuid? :artifact/type keyword? :artifact/created-at inst?
   :artifact/content-hash string? :artifact/size-bytes nat-int? :artifact/provenance map?
   (optional/optional-key :artifact/metadata) map?})

(defn- ^{:stratum 0} conforms? [schema value]
  (let [allowed (set (map #(if (optional/optional-key? %) (:key %) %) (keys schema)))]
    (and (map? value) (every? allowed (keys value))
         (:valid? (validation/validate-schema schema value)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} produced? [owner descriptor]
  (let [origin (:artifact/provenance descriptor)
        tools (:provenance/tool-executions origin)]
    (and (map? descriptor)
         (not (anomaly/anomaly? (artifact/content-digest descriptor)))
         (metadata/valid? descriptor)
         ;; The signing profile has one encoding for lists and vectors.
         (wire/vector-sequences? descriptor)
         (conforms? descriptor-schema (dissoc descriptor :record/binding))
         (conforms? domain/provenance-schema origin)
         (uuid? (:workflow/attempt-id owner)) (pos-int? (:authority/fence-generation owner))
         (= (:workflow/id owner) (:provenance/workflow-id origin))
         (contains? origin :provenance/created-by-event-id)
         (contains? origin :provenance/source-artifacts)
         (vector? tools) (every? (partial conforms? domain/tool-execution-schema) tools))))

(defn- ^{:stratum 1} matches? [descriptor content]
  (and (bytes? content) (= (alength ^bytes content) (:artifact/size-bytes descriptor))
       (= (sha256 content) (:artifact/content-hash descriptor)
          (get-in descriptor [:artifact/provenance :provenance/content-hash]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind-artifact
  "The controller has inspected provenance and retained immutable content before signing."
  [controller owner descriptor content]
  (when (and (produced? owner descriptor) (matches? descriptor content))
    (identity/bind-record controller owner :evidence/artifact (str (:artifact/id descriptor))
                          descriptor)))

(defn ^{:stratum 2} artifact-valid?
  "Use the protected artifact ID and original producing attempt, including after a resume."
  [controller owner id descriptor content]
  (boolean
   (and (produced? owner descriptor) (bytes? content)
        (= id (:artifact/id descriptor))
        (matches? descriptor content)
        (identity/record-valid? controller owner :evidence/artifact (str id) descriptor))))

(comment ::artifact-origin)
