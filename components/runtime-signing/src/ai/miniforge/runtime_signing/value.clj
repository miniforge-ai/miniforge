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

(defn- ^{:stratum 0} claim
  "`signature` as a claim `verify` takes. A string is a signature stored
   before signatures named their key: a claim on the key in use now."
  [custody signature]
  (if (string? signature)
    {:signature/key-id (protocol/key-id custody) :signature/value signature}
    signature))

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
        verified (when-not (anomaly/anomaly? signed-bytes)
                   (protocol/verify custody signed-bytes (claim custody signature)))]
    (if (anomaly/anomaly? verified) verified (true? verified))))

(comment
  (sign nil {:a (Object.)}))
