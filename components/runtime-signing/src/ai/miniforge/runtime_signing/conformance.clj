;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.conformance
  "The checks every key custody adapter must pass (hosting-target
   contract, need 4). A check whose hook the target lacks is unrun, never
   passed."
  (:require
   [ai.miniforge.conformance.interface :as conformance]
   [ai.miniforge.runtime-signing.conformance.checks :as c]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} roundtrip
  "`[passed? detail]`: one custody and another opened after a restart both
   sign, and both verify either signature, under one key id."
  [{:keys [open]}]
  (let [custody (open)
        before (protocol/sign custody c/payload)
        restarted (open)
        signatures [before (protocol/sign restarted c/payload)]
        custodies [custody restarted]
        ids (concat (map :signature/key-id signatures) (map protocol/key-id custodies))
        detail {:signed (mapv c/signature? signatures)
                :one-key-id? (apply = ids)
                :verified (vec (for [c custodies s signatures]
                                 (c/answer-summary (protocol/verify c c/payload s))))}]
    [(= {:signed [true true] :one-key-id? true :verified [true true true true]} detail) detail]))

(defn ^{:stratum 0} false-signatures
  "`[passed? detail]`: a true signature does not verify for other bytes,
   nor do the claims made from it."
  [{:keys [open]}]
  (let [custody (open)
        signature (protocol/sign custody c/payload)]
    (if (c/signature? signature)
      (let [answer #(c/answer-summary (protocol/verify custody %1 %2))
            answers (assoc (update-vals (c/false-claims signature) (partial answer c/payload))
                           :claim/other-payload (answer c/other-payload signature))]
        [(every? false? (vals answers)) answers])
      [false {:signed? false}])))

(defn ^{:stratum 0} other-key
  "`[passed? detail]`: a signature by the key `open-other` opens, which
   that custody verifies, does not verify here, under its own key id or
   under this custody's. Nil when the target has no `open-other`."
  [{:keys [open open-other]}]
  (when open-other
    (let [custody (open)
          own-id (protocol/key-id custody)
          other (open-other)
          signature (protocol/sign other c/payload)
          answers (mapv #(c/answer-summary (protocol/verify custody c/payload %))
                        [signature (assoc signature :signature/key-id own-id)])
          two-keys? (and (c/signature? signature) (c/text? own-id)
                         (= (protocol/key-id other) (:signature/key-id signature))
                         (not= own-id (:signature/key-id signature))
                         (true? (protocol/verify other c/payload signature)))]
      [(and two-keys? (every? false? answers))
       {:two-keys? two-keys? :verified answers}])))

(defn ^{:stratum 0} access-refused
  "`[passed? detail]`: the target refused the attempt its `hook` makes on
   a key that exists. Nil when the target has no `hook`. The detail never
   holds what the hook returned: it may be the key."
  [hook {:keys [open] :as target}]
  (when-let [attempt! (get target hook)]
    (let [signed? (c/signature? (protocol/sign (open) c/payload))
          refused? (= c/refused (attempt! c/payload))]
      [(and signed? refused?) {:signed? signed? :refused? refused?}])))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} checks
  "Each check's id, and the check, a function of a target."
  [[:check/sign-verify-roundtrip roundtrip]
   [:check/false-signatures-refused false-signatures]
   [:check/other-key-refused other-key]
   [:check/key-export-refused (partial access-refused :export!)]
   [:check/signing-as-other-refused (partial access-refused :sign-as-other!)]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Run every check, each on a fresh target from `make-target`."
  [{:keys [make-target]}]
  (conformance/run checks make-target))

(comment
  (run {:make-target (constantly {:open (constantly nil)})}))
