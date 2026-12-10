;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.stored-bytes
  "The bytes the store writes for a record, and the record it reads back.

   A record crosses the disk as its EDN wire form (instants as ISO-8601
   strings), printed and encoded as UTF-8. Some values print as text that
   reads back as another value: the symbols `nil`, `true` and `1` read as
   nil, true and 1, a symbol or keyword holding a space reads as two
   tokens, a Float reads as a Double, and a lone surrogate is written as
   `?`. Some print as text that does not read at all, such as an Instant
   outside an instant field (`#object`). `lossless` reads its own bytes
   back and returns them only when they read back as the wire form. Like
   the runtime-signing canonical encoder, both encoders print readably
   whatever the caller's printer bindings."
  (:require
   [ai.miniforge.effect-transaction.codec :as codec]
   [clojure.edn :as edn])
  (:import
   [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} print-wire
  "UTF-8 bytes of `wire` printed as EDN. A lone surrogate becomes `?`."
  ^bytes [wire]
  (binding [*print-length* nil *print-level* nil *print-meta* false
            *print-namespace-maps* false *print-dup* false *print-readably* true]
    (.getBytes ^String (pr-str wire) StandardCharsets/UTF_8)))

(defn- ^{:stratum 0} read-wire
  "The EDN value `bs` holds as UTF-8 text. Throws when it does not read."
  [^bytes bs]
  (edn/read-string (String. bs StandardCharsets/UTF_8)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} encode
  "The bytes the store writes for `record`. Throws for an instant field
   that is not `inst?`."
  ^bytes [record]
  (print-wire (codec/->wire record)))

(defn ^{:stratum 1} lossless
  "The bytes the store writes for `record` when they read back as its wire
   form; nil when they would read back as another value or not at all, or
   an instant field is not `inst?`."
  [record]
  ;; Plain try: effect-transaction has no slingshot dependency (rule 211,
  ;; case 1). The codec and the EDN reader throw only for such a record.
  (try
    (let [wire (codec/->wire record)
          bs (print-wire wire)]
      (when (= wire (read-wire bs)) bs))
    (catch Exception _ nil)))

(defn ^{:stratum 1} decode
  "The record the store reads from `bs`. Throws when `bs` does not read."
  [^bytes bs]
  (codec/<-wire (read-wire bs)))

(comment
  (lossless {:effect/proposal {:pr/title (symbol "nil")}}))
