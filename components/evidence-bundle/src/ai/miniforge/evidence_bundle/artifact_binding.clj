;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.artifact-binding
  "Bind exact binary content to its producer and canonical artifact descriptor."
  (:require [ai.miniforge.workflow-identity.interface :as identity])
  (:import [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sha256 [^bytes content]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") content)]
    (apply str (map #(format "%02x" (bit-and 255 %)) digest))))

(defn- ^{:stratum 0} produced? [owner descriptor]
  (let [origin (:artifact/provenance descriptor)]
    (and (map? descriptor) (uuid? (:artifact/id descriptor))
         (keyword? (:artifact/type descriptor)) (inst? (:artifact/created-at descriptor))
         (uuid? (:workflow/attempt-id owner)) (pos-int? (:authority/fence-generation owner))
         (= (:workflow/id owner) (:provenance/workflow-id origin))
         (uuid? (:provenance/created-by-event-id origin))
         (keyword? (:provenance/phase origin)) (keyword? (:provenance/agent origin))
         (uuid? (:provenance/agent-instance-id origin)) (inst? (:provenance/created-at origin))
         (vector? (:provenance/source-artifacts origin)) (every? uuid? (:provenance/source-artifacts origin))
         (vector? (:provenance/tool-executions origin))
         (not (contains? descriptor :artifact/content)))))

;------------------------------------------------------------------------------ Layer 1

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
