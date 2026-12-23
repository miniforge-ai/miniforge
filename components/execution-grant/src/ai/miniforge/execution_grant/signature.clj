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
   cannot encode losslessly, such as a character in its scope, from the
   signer's own anomaly `refused`."
  [grant refused]
  (anomaly/sub-anomaly :invalid-input :anomalies.execution-grant/invalid
                       (msg/t :grant/unsignable)
                       {:grant/id (:grant/id grant)
                        :error (get-in refused [:anomaly/data :error])}))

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
   that kept the runtime's custody from signing; or an `:invalid-input`
   anomaly when a field holds a value the signer cannot encode (`Scope`
   admits any value)."
  [grant]
  (let [signature (signing/sign (signing/runtime-custody) (issued-fields grant))]
    (cond
      (not (anomaly/anomaly? signature)) (assoc grant :grant/signature signature)
      (= :invalid-input (:anomaly/type signature)) (unsignable grant signature)
      :else signature)))

(defn ^{:stratum 1} check-signature
  "Whether `grant` carries this runtime's signature over its issued fields,
   or the anomaly that kept the runtime's custody from telling."
  [grant]
  (and (map? grant)
       (signing/check (signing/runtime-custody) (issued-fields grant) (:grant/signature grant))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} signed?
  "True only when the grant signature verifies."
  [grant]
  (true? (check-signature grant)))

(comment
  (signed? {}))
