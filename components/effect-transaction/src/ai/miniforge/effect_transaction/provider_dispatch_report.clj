;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.effect-transaction.provider-dispatch-report
  "Common diagnostics and outcome classification for an unconfirmed dispatch.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} diagnostics
  ([unconfirmed invalid]
   (diagnostics unconfirmed invalid nil))
  ([unconfirmed invalid not-submitted]
   (cond-> {:dispatch/unconfirmed-message unconfirmed :dispatch/invalid-message invalid}
     (some? not-submitted) (assoc :dispatch/not-submitted-message not-submitted))))

(defn- ^{:stratum 0} failure [outcome text]
  {:effect/outcome outcome :effect/failure text})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} not-submitted [messages]
  (failure :failed (get messages :dispatch/not-submitted-message (:dispatch/unconfirmed-message messages))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} unconfirmed [messages invoked?]
  (if invoked?
    (failure :unknown-outcome (:dispatch/unconfirmed-message messages))
    (not-submitted messages)))

(comment (unconfirmed {} true))
