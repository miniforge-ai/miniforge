;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-spec
  "Closed wire vocabulary for the fixed cwd-bound run-record worker."
  (:require [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} maximum-record-bytes
  "Protocol ceiling, not a deployment default; each caller supplies its smaller bound."
  1048576)

(def ^{:stratum 0} metadata-allowance-bytes
  "UUID, operation, checksum and EDN keys fit independently of record content."
  4096)

(def ^{:stratum 0} RecordId
  [:re #"\A[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\z"])

(def ^{:stratum 0} Checksum [:re #"\A[0-9a-f]{64}\z"])

(defn- ^{:stratum 0} fields [operation & entries]
  (into [:map [:record/operation [:= operation]]] entries))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} RecordByteLimit [:int {:min 1 :max maximum-record-bytes}])

(def ^{:stratum 1 :private true} content-field
  [:record/content [:string {:min 1 :max (* 2 maximum-record-bytes)}]])

(def ^{:stratum 1 :private true} Identity
  [:map {:closed true} [:record/id RecordId]])

(def ^{:stratum 1} Reply
  [:or
   [:map {:closed true}
    [:record/status [:enum :missing :reserved :busy :refused :conflict]]
    [:record/content :nil] [:record/checksum [:= :absent]]]
   [:map {:closed true}
    [:record/status [:enum :observed :created :written :conflict]]
    [:record/content [:string {:max (* 2 maximum-record-bytes)}]]
    [:record/checksum Checksum]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Request
  [:multi {:dispatch :record/operation}
   [:read (mu/merge Identity (fields :read))]
   [:reserve (mu/merge Identity (fields :reserve content-field))]
   [:compare-and-write (mu/merge Identity (fields :compare-and-write content-field
                                                  [:record/expected [:or [:= :absent] Checksum]]))]
   [:compare-bound (mu/merge Identity (fields :compare-bound content-field [:record/expected Checksum]))]])

(comment Request)
