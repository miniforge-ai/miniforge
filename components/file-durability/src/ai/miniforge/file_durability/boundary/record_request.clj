;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-request
  "Admission for the fixed worker's bounded byte protocol, before filesystem effects."
  (:require [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.record-spec :as spec]
            [ai.miniforge.file-durability.wire-text :as wire]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} byte-limit [record-byte-limit]
  (+ spec/metadata-allowance-bytes (* 2 record-byte-limit)))

(defn ^{:stratum 0} read-limit [text]
  (let [value (some-> text parse-long)]
    (when (m/validate spec/RecordByteLimit value) value)))

(defn- ^{:stratum 0} with-content [request limit-bytes]
  (let [bytes (some-> (:record/content request) reply/decode-content)]
    (when (or (nil? bytes) (<= 1 (alength ^bytes bytes) limit-bytes))
      (assoc request :record/bytes bytes))))

(def ^{:stratum 0 :private true} WorkerRequest
  [:or spec/Request
   [:map {:closed true} [:record/id spec/RecordId] [:record/operation [:= :snapshot]]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode [bytes limit-bytes]
  (let [request (-> bytes wire/utf8-text wire/decode)]
    (when (and (<= (alength ^bytes bytes) (byte-limit limit-bytes))
               (m/validate WorkerRequest request))
      (with-content request limit-bytes))))

(comment (read-limit "1024"))
