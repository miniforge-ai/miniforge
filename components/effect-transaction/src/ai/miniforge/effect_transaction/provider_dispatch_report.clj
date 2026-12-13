;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.effect-transaction.provider-dispatch-report
  "Common diagnostics and outcome classification for an unconfirmed dispatch.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} diagnostics [unconfirmed invalid]
  {:dispatch/unconfirmed-message unconfirmed
   :dispatch/invalid-message invalid})

(defn ^{:stratum 0} unconfirmed [messages invoked?]
  (let [outcome (if invoked? :unknown-outcome :failed)]
    {:effect/outcome outcome
     :effect/failure (:dispatch/unconfirmed-message messages)}))

(comment (unconfirmed {} true))
