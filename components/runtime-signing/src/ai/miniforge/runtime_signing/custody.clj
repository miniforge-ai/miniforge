;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.custody
  "A key custody that signs in this process with HMAC-SHA256."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.runtime-signing.mac :as mac]
   [ai.miniforge.runtime-signing.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-key
  "What `f` returns for the bytes `load-key` gives, or the anomaly that
   kept the key from loading."
  [load-key f]
  (let [key-bytes (load-key)]
    (if (anomaly/anomaly? key-bytes) key-bytes (f key-bytes))))

(defn- ^{:stratum 0} signature
  [payload key-bytes]
  {:signature/key-id (mac/key-id key-bytes)
   :signature/value (mac/code key-bytes payload)})

(defn- ^{:stratum 0} signed-by?
  [payload claimed key-bytes]
  ;; Copied, since a lookup in a sorted map can throw on a key its order
  ;; cannot compare.
  (let [{:signature/keys [key-id value]} (when (map? claimed) (into {} claimed))]
    (and (= key-id (mac/key-id key-bytes))
         (string? value)
         (mac/code? key-bytes payload value))))

(defn- ^{:stratum 0} not-bytes []
  (anomaly/anomaly :invalid-input (msg/t :custody/payload-not-bytes) {}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} over-key
  "A custody over the key bytes `load-key` returns, or its anomaly. It is
   called for each operation, so a key that stops being safe to use is
   refused from then on. A `reify`, not a record, so the key is not a
   field callers can read or print."
  [load-key]
  (reify protocol/KeyCustody
    (key-id [_] (with-key load-key mac/key-id))
    (sign [_ payload]
      (if (bytes? payload)
        (with-key load-key (partial signature payload))
        (not-bytes)))
    (verify [_ payload claimed]
      (if (bytes? payload)
        (with-key load-key (partial signed-by? payload claimed))
        (not-bytes)))))

(comment
  (protocol/key-id (over-key (constantly (byte-array 32)))))
