;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-reply
  "Checksums identify the canonical Base64 value, not parsed authority semantics."
  (:require [ai.miniforge.content-hash.interface :as hash])
  (:import [java.util Base64]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} decode-content [text]
  (.decode (Base64/getDecoder) ^String text))

(defn ^{:stratum 0} snapshot [status bytes]
  (let [content (when bytes (.encodeToString (Base64/getEncoder) ^bytes bytes))
        checksum (if content (hash/content-hash content) :absent)]
    {:record/status status
     :record/content content
     :record/checksum checksum}))

(comment (snapshot :missing nil))
