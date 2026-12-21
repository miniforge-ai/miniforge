;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.conformance.checks
  "What the key custody checks sign, the false signatures they try, and
   how they judge an answer. Pure but for `own?`, which asks a custody. No
   detail holds key material, a signature, or an exception's text, which
   may quote either."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.runtime-signing.mac :as mac]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} payload
  "The bytes each check signs."
  (mac/utf8 "miniforge key custody conformance"))

(def ^{:stratum 0} other-payloads
  "Bytes a signature of `payload` is not for: as many, and more."
  {:claim/same-length-payload (mac/utf8 "miniforge key custody conformancE")
   :claim/longer-payload (mac/utf8 "miniforge key custody conformance, altered")})

(def ^{:stratum 0} refused
  "What an access hook returns when the target refused the attempt."
  :access/refused)

(defn ^{:stratum 0} answer-summary
  "What a detail records of a `verify` answer: the answer when it is a
   boolean, an anomaly's type, or `:other`."
  [answer]
  (cond
    (boolean? answer) answer
    (anomaly/anomaly? answer) (:anomaly/type answer)
    :else :other))

(defn ^{:stratum 0} text? [x]
  (and (string? x) (not (str/blank? x))))

(defn- ^{:stratum 0} altered
  "`value` with the character at `i` changed to one that hex and Base64
   both use, so its length and alphabet stay the same."
  [value i]
  (str (subs value 0 i) (if (= \0 (nth value i)) \1 \0) (subs value (inc i))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} false-claims
  "Each way a claim differs from the true `signature` of `payload`, and
   the claim. All must verify as `false`: the port takes only the value
   `sign` returned, not another spelling of it."
  [{:signature/keys [key-id value] :as signature}]
  {:claim/first-altered (assoc signature :signature/value (altered value 0))
   :claim/middle-altered (assoc signature :signature/value (altered value (quot (count value) 2)))
   :claim/last-altered (assoc signature :signature/value (altered value (dec (count value))))
   :claim/cut-short (assoc signature :signature/value (subs value 0 (quot (count value) 2)))
   :claim/empty-value (assoc signature :signature/value "")
   :claim/no-value (dissoc signature :signature/value)
   :claim/other-key-id (assoc signature :signature/key-id (str key-id "x"))
   :claim/no-key-id (dissoc signature :signature/key-id)
   :claim/not-a-map value
   :claim/missing nil})

(defn ^{:stratum 1} signature?
  "True when `x` has the shape `sign` promises."
  [x]
  (and (map? x)
       (not (anomaly/anomaly? x))
       (text? (:signature/key-id x))
       (text? (:signature/value x))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} own?
  "True when `custody` takes `signature`, which names its key, as its own
   of `payload`. Until it does, its refusals prove nothing."
  [custody signature]
  (and (signature? signature)
       (= (protocol/key-id custody) (:signature/key-id signature))
       (true? (protocol/verify custody payload signature))))

(comment
  (false-claims {:signature/key-id "k" :signature/value "abcd"}))
