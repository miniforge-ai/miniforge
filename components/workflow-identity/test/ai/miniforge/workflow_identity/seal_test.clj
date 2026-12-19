;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.seal-test
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.runtime-signing.interface.protocol :as keys]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.schema-test :as fixtures]
            [clojure.test :refer [deftest is]])
  (:import [java.security MessageDigest]
           [javax.crypto Mac]
           [javax.crypto.spec SecretKeySpec]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} issued-at "2026-12-12T00:00:00Z")

(defn ^{:stratum 0} hex [^bytes data]
  (apply str (map #(format "%02x" (bit-and 255 %)) data)))

(defn ^{:stratum 0} expected [signed]
  (assoc (select-keys (:identity/claims signed) [:workflow/id :tenant/id :authority/root-id])
         :workflow/identity-digest (:identity/digest signed)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fixture-custody []
  (reify keys/KeyCustody
    (key-id [_] "test-only")
    (sign [_ payload]
      (let [mac (Mac/getInstance "HmacSHA256")]
        (.init mac (SecretKeySpec. (byte-array (range 32)) "HmacSHA256"))
        {:signature/key-id "test-only" :signature/value (hex (.doFinal mac ^bytes payload))}))
    (verify [this payload claimed] (= claimed (keys/sign this payload)))))

(defn ^{:stratum 1} fixture-claims []
  (let [hash-text (fn [^String s] (hex (.digest (MessageDigest/getInstance "SHA-256") (.getBytes s "UTF-8"))))]
    {:workflow/id #uuid "10000000-0000-4000-8000-000000000001"
     :workflow/definition-id :test/build :workflow/definition-version "1.0.0"
     :tenant/id #uuid "20000000-0000-4000-8000-000000000002"
     :principal/id #uuid "30000000-0000-4000-8000-000000000003"
     :authority/root-id "test-root" :execution/mode :governed :execution/isolation :capsule
     :execution/allowed-runtime-classes #{:docker :k8s} :policy/revision "test-α"
     :workflow/definition-digest (hash-text "definition") :workflow/spec-digest (hash-text "spec")
     :workflow/contract-digest (hash-text "contract") :workflow/intent-digest (hash-text "intent")
     :execution/constraints-digest (hash-text "constraints") :policy/digest (hash-text "policy")}))

(deftest ^{:stratum 1} subject-is-external-to-the-signed-value
  (let [controller {:issuer "trusted" :custody (signing/memory-custody)}
        claims (fixtures/example)
        signed (identity/issue controller issued-at claims)
        subject (expected signed)]
    (is (= claims (identity/verified-claims controller subject signed)))
    (doseq [k (keys subject)]
      (is (nil? (identity/verified-claims controller (dissoc subject k) signed))))
    (doseq [change [{:custody (signing/memory-custody)} {:issuer "other"}]]
      (is (nil? (identity/verified-claims (merge controller change) subject signed))))
    (doseq [bad [nil {} (assoc signed :extra 1) (assoc signed :identity/signature (:policy/digest claims))
                 (assoc-in signed [:identity/claims :principal/id] (random-uuid))]]
      (is (nil? (identity/verified-claims controller subject bad))))
    (is (nil? (identity/issue controller issued-at (dissoc claims :execution/mode))))
    (is (nil? (identity/issue controller "2026-12-12" claims)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} v1-signing-vector
  (let [controller {:issuer "test-controller" :custody (fixture-custody)}
        claims (fixture-claims)
        signed (identity/issue controller issued-at claims)]
    (is (= "db232b4b59649a7a7b22c3c8d8ebe23d64ee88b3ed58b69f669a5223f2e7d42f" (:identity/digest signed)))
    (is (= "f6c8d79c5c556e51cb737609a85cfe66ec69f405cec0894ff004fd6c2d5b9b36" (:identity/signature signed)))
    (is (= claims (identity/verified-claims controller (expected signed) signed)))))

(deftest ^{:stratum 2} floating-versions-cannot-be-signed-or-verified
  (let [custody (fixture-custody)
        controller {:issuer "test-controller" :custody custody}
        signed (identity/issue controller issued-at (fixture-claims))]
    (doseq [selector ["latest" "LATEST" " latest " "current" "*" :latest]]
      (let [claims (assoc (fixture-claims) :workflow/definition-version selector)
            unsigned (assoc (dissoc signed :identity/signature :identity/digest) :identity/claims claims)
            payload (signing/canonical-bytes unsigned)
            forged (assoc unsigned :identity/digest (hex (.digest (MessageDigest/getInstance "SHA-256") ^bytes payload))
                          :identity/signature (:signature/value (keys/sign custody payload)))]
        (is (not (identity/claims? claims)))
        (is (nil? (identity/issue controller issued-at claims)))
        (is (nil? (identity/verified-claims controller (expected forged) forged)))))))

(comment (fixture-claims))
