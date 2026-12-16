;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.hmac
  "HMAC-SHA256 over the lossless canonical encoding of a value."
  (:require
   [ai.miniforge.runtime-signing.canonical :as canonical]
   [ai.miniforge.runtime-signing.mac :as mac])
  (:import
   [java.nio CharBuffer]
   [java.nio.charset CodingErrorAction StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} utf8
  "Strict UTF-8 bytes of `s`. Throws on malformed text, such as an
   unpaired surrogate, which `String.getBytes` would replace with `?`."
  ^bytes [^String s]
  (let [encoder (-> StandardCharsets/UTF_8 .newEncoder
                    (.onMalformedInput CodingErrorAction/REPORT)
                    (.onUnmappableCharacter CodingErrorAction/REPORT))
        buffer (.encode encoder (CharBuffer/wrap s))
        out (byte-array (.remaining buffer))]
    (.get buffer out)
    out))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} canonical-bytes
  "Encode one v1 signing value as strict UTF-8."
  [value]
  (utf8 (canonical/encode value)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sign
  "Hex HMAC-SHA256 of `value`'s canonical encoding under `key-bytes`.
   Throws when `value` cannot be encoded losslessly: signing it is a
   programmer error."
  [key-bytes value]
  (mac/code key-bytes (canonical-bytes value)))

(defn ^{:stratum 2} signed?
  "True only when `signature` is the signature of `value` under `key-bytes`.
   Compared in constant time; never throws on untrusted input."
  [key-bytes value signature]
  (try
    (and (string? signature)
         (mac/code? key-bytes (canonical-bytes value) signature))
    (catch Exception _ false)))

(comment
  (sign (byte-array 32) {:a 1}))
