;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-frames
  "Bound individual stdout frames; the owner supplies the shared monotonic deadline."
  (:require [ai.miniforge.file-durability.boundary.descriptor-receipt :as receipt]
            [ai.miniforge.file-durability.boundary.record-request :as request]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.record-spec :as spec]
            [ai.miniforge.file-durability.wire-text :as wire]
            [malli.core :as m])
  (:import [java.io ByteArrayOutputStream InputStream]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} append! [^ByteArrayOutputStream output byte remaining]
  (.write output byte)
  (dec remaining))

(defn- ^{:stratum 0} consistent-payload [value limit-bytes]
  (let [bytes (some-> (:record/content value) reply/decode-content)
        confirmed (reply/snapshot (:record/status value) bytes)]
    (when (and (or (nil? bytes) (<= (alength ^bytes bytes) limit-bytes))
               (= value confirmed))
      value)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirmed-reply [value limit-bytes]
  (when (m/validate spec/Reply value) (consistent-payload value limit-bytes)))

(defn ^{:stratum 1} line! [^InputStream input limit-bytes]
  (let [output (ByteArrayOutputStream.)]
    (loop [remaining limit-bytes]
      (let [byte (.read input)]
        (cond
          (= -1 byte) nil
          (= (int \newline) byte) (wire/utf8-text (.toByteArray output))
          (zero? remaining) nil
          :else (recur (append! output byte remaining)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} identity! [input]
  (some-> (line! input spec/metadata-allowance-bytes) (str "\n") receipt/decode))

(defn ^{:stratum 2} response! [input limit-bytes]
  (some-> (line! input (request/byte-limit limit-bytes)) wire/decode (confirmed-reply limit-bytes)))

(comment (line! (java.io.ByteArrayInputStream. (.getBytes "ok\n")) spec/metadata-allowance-bytes))
