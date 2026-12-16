;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.seal
  "Authentication in the controller. Nil means issuance or verification failed."
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.runtime-signing.interface.protocol :as keys]
            [ai.miniforge.workflow-identity.schema :as schema])
  (:import [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} envelope
  {:identity/type #{:workflow-run} :identity/version #{1}
   :identity/issuer schema/text? :identity/key-id schema/text? :identity/issued-at schema/instant-text?
   :identity/encoding #{:miniforge/canonical-v1} :identity/algorithm #{:hmac-sha256}
   :identity/claims schema/claims?})

(def ^{:stratum 0} subject-keys [:workflow/id :tenant/id :authority/root-id])

(defn ^{:stratum 0} digest [^bytes payload]
  (let [hash-bytes (.digest (MessageDigest/getInstance "SHA-256") payload)]
    (apply str (map #(format "%02x" (bit-and 255 %)) hash-bytes))))

(defn ^{:stratum 0} signature [custody key-id payload]
  (let [signed (keys/sign custody payload)
        value (:signature/value signed)]
    (when (and (= key-id (:signature/key-id signed)) (schema/digest? value))
      value)))

(defn ^{:stratum 0} valid? [custody key-id payload tag]
  (and (schema/digest? tag)
       (true? (keys/verify custody payload {:signature/key-id key-id :signature/value tag}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} issue
  "Sign resolved claims. Only the authority may publish the result after reserving its UUID."
  [{:keys [issuer custody]} issued-at claims]
  (try
    (let [key-id (keys/key-id custody)
          unsigned {:identity/type :workflow-run :identity/version 1
                    :identity/encoding :miniforge/canonical-v1 :identity/algorithm :hmac-sha256
                    :identity/issuer issuer :identity/key-id key-id :identity/issued-at issued-at
                    :identity/claims claims}]
      (when (schema/closed? envelope unsigned)
        (let [payload (signing/canonical-bytes unsigned)]
          (when-let [tag (signature custody key-id payload)]
            (assoc unsigned :identity/digest (digest payload) :identity/signature tag)))))
    (catch Exception _ nil)))

(defn ^{:stratum 1} verified-claims
  "Check a protected subject and digest against the entire envelope with pinned issuer and key."
  [{:keys [issuer custody]} expected signed]
  (try
    (when (and (map? signed) (not (record? signed)))
      (let [unsigned (dissoc signed :identity/signature :identity/digest)
            claims (:identity/claims unsigned)
            key-id (:identity/key-id unsigned)]
        (when (and (schema/closed? envelope unsigned)
                   (= issuer (:identity/issuer unsigned))
                   (= key-id (keys/key-id custody))
                   (= (select-keys expected subject-keys) (select-keys claims subject-keys)))
          (let [payload (signing/canonical-bytes unsigned)]
            (when (and (= (:workflow/identity-digest expected) (:identity/digest signed) (digest payload))
                       (valid? custody key-id payload (:identity/signature signed)))
              claims)))))
    (catch Exception _ nil)))

(comment (verified-claims {} {} {}))
