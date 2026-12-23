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
  "`[passed? detail]`: one custody and another opened after a restart each
   sign three payloads, and both verify every signature for its payload, under
   one key id."
  [{:keys [open]}]
  (let [payloads (cons c/payload (vals c/other-payloads))
        sign-all (fn [custody] (mapv #(vector % (protocol/sign custody %)) payloads))
        custody (open)
        before (sign-all custody)
        restarted (open)
        signed (into before (sign-all restarted))
        custodies [custody restarted]
        ids (concat (map (comp :signature/key-id peek) signed) (map protocol/key-id custodies))
        detail {:signed (mapv (comp c/signature? peek) signed)
                :one-key-id? (apply = ids)
                :verified (vec (for [c custodies [payload signature] signed]
                                 (c/answer-summary (protocol/verify c payload signature))))}]
    [(= {:signed (repeat 6 true) :one-key-id? true :verified (repeat 12 true)} detail) detail]))

(defn ^{:stratum 0} false-signatures
  "`[passed? detail]`: a true signature does not verify for other bytes,
   nor do the claims made from it."
  [{:keys [open]}]
  (let [custody (open)
        signature (protocol/sign custody c/payload)]
    (if (c/own? custody signature)
      (let [answer #(c/answer-summary (protocol/verify custody %1 %2))
            answers (merge (update-vals (c/false-claims signature) (partial answer c/payload))
                           (update-vals c/other-payloads #(answer % signature)))]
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
          two-keys? (and (c/own? other signature) (c/text? own-id)
                         (not= own-id (:signature/key-id signature)))]
      [(and two-keys? (every? false? answers))
       {:two-keys? two-keys? :verified answers}])))

(defn ^{:stratum 0} access-refused
  "`[passed? detail]`: the target refused the attempt its `hook` makes on
   a key that signs. Nil when the target has no `hook`. The detail never
   holds what the hook returned: it may be the key."
  [hook {:keys [open] :as target}]
  (when-let [attempt! (get target hook)]
    (let [custody (open)
          signed? (c/own? custody (protocol/sign custody c/payload))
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
