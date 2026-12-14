;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.credentials
  "The credentials that were issued, and what each may touch. It keeps
   a digest of each secret, never the secret."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-admission.messages :as msg]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.string :as str]
   [malli.core :as m])
  (:import
   [java.security MessageDigest SecureRandom]
   [java.time Instant]
   [java.util Base64]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} secret-bytes
  "The length of a secret: 256 bits, so it cannot be guessed."
  32)

(def ^{:private true :stratum 0} scope? (m/validator registry-scope/Scope))

(defn- ^{:stratum 0} sha-256 ^bytes [^String text]
  (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text "UTF-8")))

(defn- ^{:stratum 0} live? [^Instant now {:keys [expires-at]}]
  (.isBefore now expires-at))

(defn- ^{:stratum 0} basic
  "The username and password in an `Authorization` header's value, or nil."
  [authorization]
  (when-let [[_ encoded] (re-matches #"(?i)basic +([A-Za-z0-9+/]+={0,2})" (or authorization ""))]
    (try
      (let [[username password] (str/split (String. (.decode (Base64/getDecoder) ^String encoded) "UTF-8") #":" 2)]
        (when password [username password]))
      (catch IllegalArgumentException _ nil))))

(defn ^{:stratum 0} revoke!
  "Take the credential `id` out of `issued`."
  [issued id]
  (swap! issued dissoc id))

(defn ^{:stratum 0} permits?
  "True when `held` may touch every one of `repositories`."
  [{prefix :repositories} repositories]
  (every? #(str/starts-with? % prefix) repositories))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} new-secret []
  (let [random (byte-array secret-bytes)]
    (.nextBytes (SecureRandom.) random)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) random)))

(defn ^{:stratum 1} holder
  "The credential an `Authorization` header's value proves, or nil when it
   proves none that works at `now`."
  [issued authorization now]
  (let [[username password] (basic authorization)
        held (get @issued username)]
    (when (and held
               (MessageDigest/isEqual (:digest held) (sha-256 password))
               (live? now held))
      held)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} issue!
  "Add to `issued` a credential for the run `scope` names on `host`, and
   return it, or an anomaly when `scope` cannot be used. The credentials
   that expired by `now` are dropped."
  [issued host {:scope/keys [expires-at] :as scope} now]
  (if-not (and (scope? scope) (live? now {:expires-at expires-at}))
    (anomaly/anomaly :invalid-input (msg/t :scope/invalid) {})
    (let [id (str (random-uuid))
          secret (new-secret)
          prefix (registry-scope/run-prefix host scope)]
      (swap! issued (fn [held]
                      (assoc (into {} (filter (comp (partial live? now) val)) held)
                             id {:digest (sha-256 secret)
                                 :repositories (subs prefix (inc (count host)))
                                 :expires-at expires-at})))
      {:credential/id id
       :credential/prefix prefix
       :credential/username id
       :credential/secret secret
       :credential/expires-at expires-at})))
