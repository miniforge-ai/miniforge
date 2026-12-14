;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.checkpoint
  "The checkpoint a chained sink keeps in a ledger: the receipt of the
   newest entry, and the next entry's text while it is pending. Every entry
   is named pending before it is stored, and whoever finds one pending
   stores it, so an entry stored any other way breaks the chain."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.anomalies :as anomalies]
   [ai.miniforge.audit-sink.chain :as chain]
   [ai.miniforge.audit-sink.entry :as entry]
   [ai.miniforge.audit-sink.store :as store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} retry
  "What one append step returns when the append should start again."
  ::retry)

(defn ^{:stratum 0} next-sequence
  "The sequence number of the entry after `checkpoint`'s (nil: none yet)."
  [checkpoint]
  (inc (get checkpoint :audit/sequence 0)))

(defn ^{:stratum 0} receipt-readable?
  "True when `checkpoint` holds a whole receipt, or none: its keys absent,
   not present with nil."
  [{:audit/keys [sequence digest] :as checkpoint}]
  (or (empty? (select-keys checkpoint [:audit/sequence :audit/digest]))
      (and (pos-int? sequence) (string? digest))))

(defn ^{:stratum 0} pending-readable?
  [{:audit/keys [pending] :as checkpoint}]
  (or (not (contains? checkpoint :audit/pending)) (string? pending)))

(defn ^{:stratum 0} conflict?
  "True when `answer` is a ledger write that lost a race."
  [answer]
  (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype answer)))

(defn ^{:stratum 0} write-once-stored!
  "Make `receipt` the checkpoint at `revision` when `stored` is true;
   otherwise `stored`, the store's anomaly."
  [ledger k revision receipt stored]
  (if (anomaly/anomaly? stored)
    stored
    (ledger/write-entry! ledger k revision receipt)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-pending
  "`checkpoint` naming `record`'s entry pending, claimed by the append
   whose own id is `claim`."
  [checkpoint record claim]
  (assoc checkpoint
         :audit/pending (entry/encode (next-sequence checkpoint) (:audit/digest checkpoint) record)
         :audit/claim claim))

(defn ^{:stratum 1} readable?
  "True when `checkpoint` is one a sink writes: nil, or a map holding a
   receipt or none, and a pending text or none. A key present with nil is
   not none."
  [checkpoint]
  (or (nil? checkpoint)
      (and (map? checkpoint)
           (receipt-readable? checkpoint)
           (pending-readable? checkpoint))))

(defn ^{:stratum 1} settle!
  "Store the pending entry of the checkpoint at `revision`, then make it
   the checkpoint. Its receipt, or an anomaly."
  [entries ledger k {:ledger/keys [revision] current :ledger/entry}]
  (let [sequence (next-sequence current)
        text (:audit/pending current)]
    (if-let [fault (chain/link-fault sequence (:audit/digest current) text)]
      (anomalies/chain-broken sequence fault)
      (let [receipt (entry/text-receipt text)
            stored (store/store-once! entries sequence text)
            written (write-once-stored! ledger k revision receipt stored)]
        (if (anomaly/anomaly? written) written receipt)))))

(defn ^{:stratum 1} claim-blocker
  "Why no claim may follow the checkpoint read as `found`; nil when one
   may. An entry already stored at the next sequence means `retry` when
   the checkpoint has moved since, as another append's claim moves it;
   otherwise the chain is broken by an entry stored without a claim. A
   store or ledger that cannot answer gives its anomaly."
  [entries ledger k found]
  (let [sequence (next-sequence (:ledger/entry found))
        stored (store/entry-text entries sequence)
        reread (delay (ledger/read-entry ledger k))]
    (cond
      (nil? stored) nil
      (anomaly/anomaly? stored) stored
      (anomaly/anomaly? @reread) @reread
      (not= (:ledger/revision found) (:ledger/revision @reread)) retry
      :else (anomalies/chain-broken sequence :chain/unclaimed))))

(defn ^{:stratum 1} retry-unless-failed
  "`retry` once settling a pending entry gave `settled`: a receipt, or a
   lost race to another append storing it. Otherwise `settled`, the
   anomaly."
  [settled]
  (if (or (not (anomaly/anomaly? settled)) (conflict? settled))
    retry
    settled))

(defn ^{:stratum 1} own-receipt
  "The receipt of the entry `claimed` named pending, once settling it gave
   `settled`. A conflict means another append stored that entry first. A
   broken chain stays that anomaly. Any other anomaly leaves the entry
   pending for the next append to store: `append-pending`, carrying the
   receipt, so the caller does not append the record again."
  [claimed settled]
  (let [receipt (entry/text-receipt (:audit/pending claimed))]
    (cond
      (conflict? settled) receipt
      (anomalies/chain-broken? settled) settled
      (anomaly/anomaly? settled) (anomalies/append-pending receipt settled)
      :else settled)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} claim-outcome
  "What an append returns once writing `claimed` as the checkpoint failed
   at `failed`, not a lost race. A ledger can make a write and then lose
   the answer, as over a network, so the checkpoint is read again. Still
   `claimed`, its claim id included: the claim is written again, and
   settled once that write succeeds, so its entry is never stored ahead of
   a claim that may not survive a crash. Its text stored at its sequence:
   another append settled it, or stored a byte-identical record there, so
   `append-unknown`. Neither: it was not written, and `failed` is
   returned, to retry. A ledger or store that cannot answer, or a claim
   not written again, gives `append-unknown`."
  [entries ledger k claimed failed]
  (let [text (:audit/pending claimed)
        unknown (anomalies/append-unknown (entry/text-receipt text) failed)
        now (ledger/read-entry ledger k)
        stored (delay (store/entry-text entries (next-sequence claimed)))
        again (delay (ledger/write-entry! ledger k (:ledger/revision now) claimed))]
    (cond
      (anomaly/anomaly? now) unknown
      (and (= claimed (:ledger/entry now)) (anomaly/anomaly? @again)) unknown
      (= claimed (:ledger/entry now)) (own-receipt claimed (settle! entries ledger k (assoc @again :ledger/entry claimed)))
      (or (= text @stored) (anomaly/anomaly? @stored)) unknown
      :else failed)))

(comment
  (readable? {:audit/sequence 1 :audit/digest "ab"})
  (with-pending nil {:event :start} (random-uuid)))
