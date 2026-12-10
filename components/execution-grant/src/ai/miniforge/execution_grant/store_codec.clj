;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.store-codec
  "Internal execution-grant serialization shared by sibling namespaces.
   Public vars here are not component API; consumers outside this component use interface."
  (:require [ai.miniforge.execution-grant.temporal :as temporal])
  (:import [java.nio CharBuffer]
           [java.nio.charset CodingErrorAction StandardCharsets]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} wire-text [wire]
  (binding [*print-length* nil *print-level* nil *print-dup* false *print-readably* true
            *print-meta* false *print-namespace-maps* false]
    (pr-str wire)))

(defn- ^{:stratum 0} strict-encoder []
  (doto (.newEncoder StandardCharsets/UTF_8)
    (.onMalformedInput CodingErrorAction/REPORT)
    (.onUnmappableCharacter CodingErrorAction/REPORT)))

(def ^{:stratum 0} instant-keys
  [:grant/issued-at :grant/expires-at :grant/revoked-at
   :authority/created-at :authority/stopped-at])

(defn- ^{:stratum 0} transform-instant
  [convert record k]
  (if-some [value (get record k)]
    (assoc record k (convert value))
    record))

(defn- ^{:stratum 0} wire-instant [value]
  (str (temporal/->instant value)))

(defn- ^{:stratum 0} read-instant [value] (Instant/parse value))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} strict-utf8 [text]
  (let [encoder (strict-encoder)
        buffer (.encode encoder (CharBuffer/wrap text))
        bytes (byte-array (.remaining buffer))]
    (.get buffer bytes)
    bytes))

(defn ^{:stratum 1} ->wire [record]
  (reduce (partial transform-instant wire-instant) record instant-keys))

(defn ^{:stratum 1} <-wire [record]
  (reduce (partial transform-instant read-instant) record instant-keys))

(defn ^{:stratum 1} normalize [record]
  (reduce (partial transform-instant temporal/->instant) record instant-keys))

(comment
  (<-wire (->wire {:grant/revoked-at nil})))
