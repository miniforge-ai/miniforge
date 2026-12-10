;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.signature
  "The runtime's signature over a grant's issued fields.

   Revocation is outside the signature: the store records it as a separate
   marker after issue, and a revoked grant must still verify as the one the
   runtime issued. Deleting that marker is not detected here.

   The signed timestamps reach the encoder as Instants whatever `inst?`
   type the grant holds. A java.sql.Date or java.sql.Time timestamp, which
   cannot convert with `toInstant`, can then be signed, and a grant still
   verifies after the store reads its timestamps back as Instants."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.messages :as msg]
   [ai.miniforge.execution-grant.temporal :as temporal]
   [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} signed-timestamps
  "The grant timestamps inside the signature."
  [:grant/issued-at :grant/expires-at])

(defn- ^{:stratum 0} instant-at
  "`fields` with the timestamp under `k` as an Instant. A value that is not
   `inst?` is left as it is, so it fails verification instead of throwing."
  [fields k]
  (if (inst? (get fields k))
    (update fields k temporal/->instant)
    fields))

(defn- ^{:stratum 0} unsignable
  "The `:invalid-input` anomaly for a grant holding a value the signer
   cannot encode losslessly, such as a character in its scope."
  [grant e]
  (anomaly/sub-anomaly :invalid-input :anomalies.execution-grant/invalid
                       (msg/t :grant/unsignable)
                       {:grant/id (:grant/id grant) :error (ex-message e)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} issued-fields
  "What the signature covers: `grant` without its signature or revocation
   marker, with its timestamps as Instants."
  [grant]
  (reduce instant-at
          (dissoc grant :grant/signature :grant/revoked-at :grant/revocation-reason)
          signed-timestamps))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sign
  "`grant` carrying the runtime signature of its issued fields; the anomaly
   that kept the runtime key from loading; or an `:invalid-input` anomaly
   when a field holds a value the signer cannot encode (`Scope` admits any
   value)."
  [grant]
  (let [key-bytes (signing/load-or-create-key!)]
    (if (anomaly/anomaly? key-bytes)
      key-bytes
      ;; Plain try: execution-grant has no slingshot dependency (rule 211,
      ;; case 1). signing/sign throws only for a value it cannot encode.
      (try
        (assoc grant :grant/signature (signing/sign key-bytes (issued-fields grant)))
        (catch Exception e (unsignable grant e))))))

(defn ^{:stratum 2} signed?
  "True only when `grant` carries this runtime's signature over its issued
   fields. False when the key cannot load."
  [grant]
  (let [key-bytes (signing/load-or-create-key!)]
    (and (map? grant)
         (not (anomaly/anomaly? key-bytes))
         (signing/signed? key-bytes (issued-fields grant) (:grant/signature grant)))))

(comment
  (signed? {}))
