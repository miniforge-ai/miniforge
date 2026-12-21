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

(defn- ^{:stratum 0} unsignable
  "The `:invalid-input` anomaly for a grant holding a value the signer
   cannot encode losslessly, such as a character in its scope."
  [grant e]
  (anomaly/sub-anomaly :invalid-input :anomalies.execution-grant/invalid
                       (msg/t :grant/unsignable)
                       {:grant/id (:grant/id grant) :error (ex-message e)}))

(defn- ^{:stratum 0} issued-fields
  "The fields the signature covers, with timestamps normalized to Instants."
  [grant]
  (reduce (fn [fields k]
            (if (inst? (get fields k))
              (update fields k temporal/->instant)
              fields))
          (dissoc grant :grant/signature :grant/revoked-at :grant/revocation-reason)
          [:grant/issued-at :grant/expires-at]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sign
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

(defn ^{:stratum 1} check-signature
  "Verify the signature or return the anomaly that prevented key access."
  [grant]
  (anomaly/let-ok [key-bytes (signing/load-or-create-key!)]
    (and (map? grant)
         (signing/signed? key-bytes (issued-fields grant) (:grant/signature grant)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} signed?
  "True only when the grant signature verifies."
  [grant]
  (true? (check-signature grant)))

(comment
  (signed? {}))
