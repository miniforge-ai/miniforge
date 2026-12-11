;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.sink
  "An audit sink over an entry store and a checkpoint in a ledger. Reads
   check the whole chain through the checkpoint."
  (:require
   [ai.miniforge.agent-environment.interface.ledger :as ledger]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.anomalies :as anomalies]
   [ai.miniforge.audit-sink.append :as append]
   [ai.miniforge.audit-sink.chain :as chain]
   [ai.miniforge.audit-sink.checkpoint :as checkpoint]
   [ai.miniforge.audit-sink.entry :as entry]
   [ai.miniforge.audit-sink.interface.protocol :as protocol]
   [ai.miniforge.audit-sink.store :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ledger-key
  "The ledger key of sink `sink-id`'s checkpoint."
  [sink-id]
  [:audit-sink sink-id])

(defn ^{:stratum 0} valid-range?
  "True when `start` and `end` name a range: `start` a positive integer,
   `end` nil or an integer no smaller."
  [start end]
  (and (pos-int? start) (or (nil? end) (and (int? end) (<= start end)))))

(defn ^{:stratum 0} in-range?
  "True when `checked`'s sequence is in the half-open range from `start`
   to `end`."
  [start end {:audit/keys [sequence]}]
  (and (<= start sequence) (or (nil? end) (< sequence end))))

(defn ^{:stratum 0} walk-checkpoint
  "The chain walked through the checkpoint the ledger gave as `found`, or
   an anomaly."
  [entries found]
  (let [current (:ledger/entry found)]
    (cond
      (anomaly/anomaly? found) found
      (not (checkpoint/readable? current)) (anomalies/checkpoint-unreadable current)
      :else (chain/walk (partial store/entry-text entries) current))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-entries
  "The entries from `start` up to `end`, the chain checked through the
   checkpoint under ledger key `k`; or an anomaly."
  [entries ledger k start end]
  (if-not (valid-range? start end)
    (anomalies/invalid-range start end)
    (let [walked (walk-checkpoint entries (ledger/read-entry ledger k))
          {:chain/keys [broken-at fault]} walked]
      (cond
        (anomaly/anomaly? walked) walked
        broken-at (anomalies/chain-broken broken-at fault)
        :else (filterv (partial in-range? start end) (:chain/entries walked))))))

;------------------------------------------------------------------------------ Layer 2

(defrecord ^{:stratum 2} ChainedSink [entries ledger k]
  protocol/AuditSink
  (append! [_ record]
    (if (entry/round-trips? record)
      (append/append-entry! entries ledger k record)
      (anomalies/invalid-record record)))
  (read-range [_ start end]
    (read-entries entries ledger k start end)))

(comment
  (require '[ai.miniforge.audit-sink.memory :as memory]
           '[ai.miniforge.agent-environment.interface :as agent-environment])
  (let [sink (->ChainedSink (memory/create) (agent-environment/memory-ledger) (ledger-key "repl"))]
    (protocol/append! sink {:event :start})
    (protocol/read-range sink 1 nil)))
