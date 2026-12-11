;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.conformance
  "The checks every audit sink adapter must pass (hosting-target contract,
   need 5). Each check takes a fresh target, appends through one sink, and
   reads through another opened over the same storage, as after a restart.
   A check whose tampering hook the target lacks is unrun, never passed."
  (:require
   [ai.miniforge.audit-sink.conformance.checks :as c]
   [ai.miniforge.audit-sink.interface.protocol :as protocol]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tamperings
  "Each detection check: its id, the target hook it needs, and how it
   tampers with the stored entries through that hook."
  [[:check/rewritten-middle-entry-detected :rewrite! c/rewrite-middle!]
   [:check/rewritten-last-entry-detected :rewrite! c/rewrite-last!]
   [:check/deleted-newest-entries-detected :delete! c/delete-newest!]])

(defn ^{:stratum 0} roundtrip
  "`[passed? detail]` for the append and read roundtrip across two
   restarts."
  [{:keys [open]}]
  (let [sink (open)
        receipts (conj (mapv (partial protocol/append! sink) c/records)
                       (protocol/append! (open) c/later-record))
        restarted (open)
        whole (protocol/read-range restarted c/first-sequence nil)
        middle (protocol/read-range restarted c/middle-sequence (inc c/middle-sequence))
        middle-index (dec c/middle-sequence)]
    [(and (c/numbered? receipts)
          (c/read-back? receipts (conj c/records c/later-record) whole)
          (c/read-back? [(get receipts middle-index)] [(get c/records middle-index)] middle))
     {:receipts (mapv :audit/sequence receipts)
      :whole (c/summary whole)
      :middle (c/summary middle)}]))

(defn ^{:stratum 0} tampered
  "`[passed? detail]` for a fresh target from `make-target`, tampered with
   by `tamper!` through its `hook`; nil when it has no `hook`. Then two
   reads, each first on a sink of its own, opened after the tampering:
   the range ending at the middle entry, before any tampered one, and
   every entry. Passed when both are chain-broken anomalies, since a read
   checks the whole chain. Passed too when the hook gave `refused` and
   both still give back their records."
  [make-target hook tamper!]
  (let [{:keys [open] :as target} (make-target)]
    (when-let [hook-fn (get target hook)]
      (let [sink (open)
            receipts (mapv (partial protocol/append! sink) c/records)
            refused? (= c/refused (tamper! hook-fn))
            prefix (protocol/read-range (open) c/first-sequence c/middle-sequence)
            read (protocol/read-range (open) c/first-sequence nil)]
        [(and (c/numbered? receipts)
              (if refused?
                (and (c/read-back? receipts c/records read)
                     (c/read-back? (c/before-middle receipts) (c/before-middle c/records) prefix))
                (and (c/chain-broken? read) (c/chain-broken? prefix))))
         {:refused? refused?
          :fault (get-in read [:anomaly/data :chain/fault])
          :read (c/summary read)
          :prefix (c/summary prefix)}]))))

(defn ^{:stratum 0} checked
  "Check `id`, run by `check`, which gives nil when the check cannot run.
   A check that throws is that check failed, and the rest still run."
  [id check]
  (try
    (if-let [[passed? detail] (check)]
      (c/result id passed? detail)
      (c/unrun id))
    (catch Exception e
      (c/result id false {:thrown (str e)}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} detection
  "Detection check `id` on a fresh target from `make-target`, unrun when
   the target lacks `hook`."
  [make-target [id hook tamper!]]
  (checked id #(tampered make-target hook tamper!)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Run every check, each on a fresh target from `make-target`, the
   roundtrip first."
  [{:keys [make-target]}]
  (into [(checked :check/append-read-roundtrip #(roundtrip (make-target)))]
        (map (partial detection make-target))
        tamperings))

(comment
  (run {:make-target (constantly {:open (constantly nil)})}))
