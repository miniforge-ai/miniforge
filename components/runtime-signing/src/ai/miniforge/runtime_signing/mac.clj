;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.mac
  "HMAC-SHA256 over bytes, and the id of a key."
  (:import
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]
   [javax.crypto Mac]
   [javax.crypto.spec SecretKeySpec]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} algorithm "HmacSHA256")

(def ^{:stratum 0} key-id-length
  "Hex characters in a key id: 128 bits. Half an authentication code, so an
   id is never also a signature."
  32)

(defn ^{:stratum 0} utf8
  ^bytes [^String s]
  (.getBytes s StandardCharsets/UTF_8))

(defn ^{:stratum 0} hex
  "Lowercase hex of a byte array."
  [^bytes bs]
  (apply str (map #(format "%02x" (bit-and (int %) 0xff)) bs)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} code
  "Hex HMAC-SHA256 of the bytes `payload` under `key-bytes`."
  [^bytes key-bytes ^bytes payload]
  (let [mac (Mac/getInstance algorithm)]
    (.init mac (SecretKeySpec. key-bytes algorithm))
    (hex (.doFinal mac payload))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} code?
  "True only when the string `claimed` is the code of `payload` under
   `key-bytes`. Compared in constant time."
  [key-bytes payload claimed]
  (MessageDigest/isEqual (utf8 (code key-bytes payload)) (utf8 claimed)))

(defn ^{:stratum 2} key-id
  "A public name for `key-bytes`: the same for the same key, and no help
   in finding it."
  [key-bytes]
  (subs (code key-bytes (utf8 "miniforge/runtime-signing/key-id")) 0 key-id-length))

(comment
  (key-id (byte-array 32)))
