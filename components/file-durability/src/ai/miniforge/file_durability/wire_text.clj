;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.wire-text
  "Single EDN values independent of ambient printer configuration."
  (:require [clojure.edn :as edn])
  (:import [java.io PushbackReader StringReader]
           [java.nio ByteBuffer]
           [java.nio.charset CodingErrorAction StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} encode [value]
  (binding [*print-length* nil *print-level* nil *print-dup* false
            *print-readably* true *print-meta* false *print-namespace-maps* false]
    (pr-str value)))

(defn ^{:stratum 0} utf8-text [bytes]
  (let [decoder (doto (.newDecoder StandardCharsets/UTF_8)
                  (.onMalformedInput CodingErrorAction/REPORT)
                  (.onUnmappableCharacter CodingErrorAction/REPORT))]
    (str (.decode decoder (ByteBuffer/wrap bytes)))))

(defn ^{:stratum 0} decode [text]
  (with-open [reader (PushbackReader. (StringReader. text))]
    (let [end (Object.)
          value (edn/read reader)
          tail (edn/read {:eof end} reader)]
      (when (identical? end tail) value))))

(comment (decode (encode {:record/operation :read})))
