;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.value
  "Signatures over values: a key custody signs the bytes of a value's
   lossless canonical encoding."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.runtime-signing.canonical :as canonical]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.runtime-signing.messages :as msg])
  (:import
   [java.nio CharBuffer]
   [java.nio.charset CodingErrorAction StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} canonical-bytes
  "The strict UTF-8 bytes of `value`'s canonical encoding. Throws for a
   value that cannot be encoded losslessly, and for text that is not
   well-formed, such as an unpaired surrogate, which `String.getBytes`
   would replace with `?`."
  ^bytes [value]
  (let [encoder (-> StandardCharsets/UTF_8 .newEncoder
                    (.onMalformedInput CodingErrorAction/REPORT)
                    (.onUnmappableCharacter CodingErrorAction/REPORT))
        buffer (.encode encoder (CharBuffer/wrap ^String (canonical/encode value)))
        out (byte-array (.remaining buffer))]
    (.get buffer out)
    out))

(defn- ^{:stratum 0} verified
  "What `custody` says of `signature` over `signed-bytes`. A string is a
   signature stored before signatures named their key, checked as a claim
   on the key in use now. When the custody cannot say that key's id, the
   anomaly `key-id` gave: passed on as a key id, the custody would reject
   the claim, and an outage would read as a forged signature. Any other
   signature goes to `verify` as it is, even one shaped like an anomaly."
  [custody signed-bytes signature]
  (if (string? signature)
    (let [id (protocol/key-id custody)]
      (if (anomaly/anomaly? id)
        id
        (protocol/verify custody signed-bytes {:signature/key-id id :signature/value signature})))
    (protocol/verify custody signed-bytes signature)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} payload
  "The bytes to sign for `value`, or an `:invalid-input` anomaly when it
   cannot be encoded losslessly."
  [value]
  (try
    (canonical-bytes value)
    (catch Exception e
      (anomaly/anomaly :invalid-input (msg/t :value/unencodable) {:error (ex-message e)}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sign
  [custody value]
  (let [bytes-to-sign (payload value)]
    (if (anomaly/anomaly? bytes-to-sign)
      bytes-to-sign
      (protocol/sign custody bytes-to-sign))))

(defn ^{:stratum 2} check
  [custody value signature]
  (let [signed-bytes (payload value)
        answer (when-not (anomaly/anomaly? signed-bytes) (verified custody signed-bytes signature))]
    (if (anomaly/anomaly? answer) answer (true? answer))))

(comment
  (sign nil {:a (Object.)}))
