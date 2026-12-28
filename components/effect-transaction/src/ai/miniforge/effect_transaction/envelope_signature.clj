;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.envelope-signature
  "The runtime's signatures over the decision envelope that allows an
   effect and over the record that binds it.

   The envelope is signed when it is minted. When the runtime proposes the
   effect, it also signs the binding: effect id, class, grant id, envelope
   and proposal together. Commit refuses a record whose envelope is
   missing, names another id, does not allow, or does not verify, and one
   whose binding does not verify, so a signed envelope copied into another
   record, or a proposal changed after it was recorded, does not commit.

   The envelope signature covers `:envelope/at` as an Instant truncated to
   the millisecond, whatever `inst?` type the envelope holds. The OPSV PR
   receipt keeps a copy of the envelope whose `:envelope/at` is a
   millisecond java.util.Date, and that copy still verifies. The record
   stores and binds the envelope in that form, and its other instants as
   `wire-text` stores them, the form the store reads back, so an unchanged
   proposal still verifies at commit."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.messages :as msg]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
   [ai.miniforge.runtime-signing.interface :as signing])
  (:import
   [java.time Instant]
   [java.time.temporal ChronoUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} allowing-decisions #{:allow :allow-with-obligations})

(def ^{:stratum 0} binding-keys
  "The record fields the runtime signs when it proposes an effect."
  [:effect/id :effect/class :effect/grant-id :effect/owner-store-id :effect/envelope-id
   :effect/envelope :effect/proposal])

(defn- ^{:stratum 0} normalize-at
  "`envelope` with `:envelope/at`, the only `inst?` field in
   `DecisionEnvelope`, as an Instant truncated to the millisecond: the form
   the envelope signature covers. A value that is not `inst?` is left as it
   is, so it fails verification instead of throwing."
  [envelope]
  (let [at (:envelope/at envelope)]
    (cond
      (instance? Instant at) (assoc envelope :envelope/at (.truncatedTo ^Instant at ChronoUnit/MILLIS))
      (inst? at) (assoc envelope :envelope/at (Instant/ofEpochMilli (inst-ms at)))
      :else envelope)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sign
  "`envelope` carrying the runtime signature. It is returned unsigned when
   the runtime's custody cannot sign, and when a field holds a value it
   cannot encode losslessly, such as a lone surrogate in a reason or
   obligation detail. Commit refuses an unsigned envelope, and `propose!`
   refuses one it cannot encode as `:invalid-input`."
  [envelope]
  (if (or (not (map? envelope)) (anomaly/anomaly? envelope))
    envelope
    (let [signature (signing/sign (signing/runtime-custody)
                                  (normalize-at (dissoc envelope :envelope/signature)))]
      (cond-> envelope
        (not (anomaly/anomaly? signature)) (assoc :envelope/signature signature)))))

(defn ^{:stratum 1} bind
  "`t` with every instant as the store reads it back (`wire-text`) and its
   envelope's `:envelope/at` as the envelope signature covers it, carrying
   the runtime signature over its binding fields; `t` so normalized but
   unsigned when the runtime's custody cannot sign (commit then refuses it),
   or with `require-signature?` that custody's anomaly. The store reads
   every java.util.Date back as an Instant, so binding a Date, such as the
   one in the OPSV proposal's copy of its envelope, would not verify at
   commit. A binding that cannot be normalized (a Date and an Instant of
   one moment as two keys) or encoded losslessly (a char, a path, a lone
   surrogate) is an `:invalid-input` anomaly. A record past the store's
   bounds (`wire-text/past-bound`) is refused first, as the store refuses
   it, so a deeper value cannot overflow the stack and an infinite one
   cannot hang while it is normalized or signed."
  ([t] (bind t false))
  ([t require-signature?]
   (let [unencodable #(anomaly/anomaly :invalid-input (msg/t :record/unencodable)
                                       {:effect/id (:effect/id t) :error %})]
     ;; Plain try: effect-transaction has no slingshot dependency (rule 211, case 1).
     (try
       (if-let [bound (wire-text/past-bound t)]
         (wire-text/bound-refusal t bound)
         (let [t (cond-> (wire-text/normalize-instants t)
                   (contains? t :effect/envelope) (update :effect/envelope normalize-at))
               signature (signing/sign (signing/runtime-custody) (select-keys t binding-keys))]
           (cond
             (not (anomaly/anomaly? signature)) (assoc t :effect/signature signature)
             (= :invalid-input (:anomaly/type signature)) (unencodable (get-in signature [:anomaly/data :error]))
             require-signature? signature
             :else t)))
       (catch Exception e
         (unencodable (ex-message e)))))))

(defn ^{:stratum 1} check-signature
  "Whether `envelope` carries the runtime's signature, or the anomaly that
   kept the runtime's custody from telling."
  [envelope]
  (and (map? envelope)
       (signing/check (signing/runtime-custody)
                      (normalize-at (dissoc envelope :envelope/signature))
                      (:envelope/signature envelope))))

(defn ^{:stratum 1} check-binding
  "Whether `t` carries an allowing envelope under the id it names, signed
   by the runtime, and the runtime's signature over its binding; or the
   anomaly that kept the runtime's custody from telling. A key that changes
   between the two checks fails the second."
  [t]
  (let [custody (signing/runtime-custody)
        envelope (:effect/envelope t)]
    (anomaly/let-ok [envelope-signed? (and (map? envelope)
                                           (= (:envelope/id envelope) (:effect/envelope-id t))
                                           (contains? allowing-decisions (:envelope/decision envelope))
                                           (signing/check custody (normalize-at (dissoc envelope :envelope/signature))
                                                          (:envelope/signature envelope)))]
      (and envelope-signed?
           (signing/check custody (select-keys t binding-keys) (:effect/signature t))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} signed?
  "True only when the envelope carries the runtime signature."
  [envelope]
  (true? (check-signature envelope)))

(defn ^{:stratum 2} refusal
  "Nil when the runtime-signed envelope and binding verify, else a denial."
  [t]
  (when-not (true? (check-binding t))
    {:grant/outcome :envelope-unsigned :effect/id (:effect/id t)}))

(comment
  (refusal {}))
