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
  "Append `records`, restart and append `later-record`, restart again, and
   read the whole chain and the middle entry alone. Returns
   `[passed? detail]`."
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
     {:receipts (mapv :audit/sequence receipts) :whole (c/summary whole) :middle (c/summary middle)}]))

(defn ^{:stratum 0} tampered
  "Append `records`, tamper with them by calling `tamper!` on the target's
   `hook`, restart and read. Returns `[passed? detail]`: passed when the
   read is a chain-broken anomaly."
  [{:keys [open] :as target} hook tamper!]
  (let [sink (open)
        receipts (mapv (partial protocol/append! sink) c/records)
        _ (tamper! (get target hook))
        read (protocol/read-range (open) c/first-sequence nil)
        fault (c/chain-fault read)]
    [(and (c/numbered? receipts) (some? fault))
     {:fault fault :read (c/summary read)}]))

(defn ^{:stratum 0} checked
  "Check `id`, run by `check`. A check that throws is that check failed,
   and the rest still run."
  [id check]
  (try
    (let [[passed? detail] (check)]
      (c/result id passed? detail))
    (catch Exception e
      (c/result id false {:thrown (str e)}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} detection
  "Detection check `id` on `target`, unrun when the target lacks `hook`."
  [target [id hook tamper!]]
  (if (get target hook)
    (checked id #(tampered target hook tamper!))
    (c/unrun id)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Run every check, each on a fresh target from `make-target`. A target is
   a map. `(:open target)` opens a sink over the target's storage; calling
   it again opens another, as after a restart. Two optional hooks tamper
   with what is stored. `:rewrite!` takes a sequence number and a record,
   and stores in that entry's place one the adapter would write for the
   record, linked to the entry before. `:delete!` takes a sequence number
   and removes that entry. Returns one `{:check/id :check/outcome
   :check/detail}` per check."
  [{:keys [make-target]}]
  (into [(checked :check/append-read-roundtrip #(roundtrip (make-target)))]
        (map #(detection (make-target) %))
        tamperings))

(comment
  (run {:make-target (constantly {:open (constantly nil)})}))
