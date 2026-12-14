;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.anomalies
  "The anomalies an audit sink returns."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} chain-broken
  "The chain does not verify at entry `sequence`, for reason `fault`."
  [sequence fault]
  (anomaly/sub-anomaly :fault :anomalies.audit-sink/chain-broken
                       (msg/t :chain/broken {:sequence sequence})
                       {:audit/sequence sequence :chain/fault fault}))

(defn ^{:stratum 0} chain-broken?
  "True when `answer` is a chain-broken anomaly."
  [answer]
  (= :anomalies.audit-sink/chain-broken (anomaly/subtype answer)))

(defn ^{:stratum 0} append-pending
  "The record is claimed as the entry `receipt` names, but storing it
   stopped at `cause`. The next append stores it first, so the record
   must not be appended again."
  [receipt cause]
  (anomaly/sub-anomaly :unavailable :anomalies.audit-sink/append-pending
                       (msg/t :append/pending {:sequence (:audit/sequence receipt)})
                       {:audit/receipt receipt :audit/cause cause}))

(defn ^{:stratum 0} append-unknown
  "Claiming the entry `receipt` names failed at `cause`, and whether the
   claim was written could not be told. An append that begins after this
   and succeeds stores it, or keeps it from landing late. The entry at the
   receipt's sequence then has the receipt's digest only if the record, or
   a byte-identical one, is stored."
  [receipt cause]
  (anomaly/sub-anomaly :unavailable :anomalies.audit-sink/append-unknown
                       (msg/t :append/unknown {:sequence (:audit/sequence receipt)})
                       {:audit/receipt receipt :audit/cause cause}))

(defn ^{:stratum 0} checkpoint-unreadable
  "The ledger holds `checkpoint`, which no sink writes."
  [checkpoint]
  (anomaly/sub-anomaly :fault :anomalies.audit-sink/checkpoint-unreadable
                       (msg/t :checkpoint/unreadable) {:audit/checkpoint checkpoint}))

(defn ^{:stratum 0} invalid-record
  "`record` cannot be appended."
  [record]
  (anomaly/sub-anomaly :invalid-input :anomalies.audit-sink/invalid-record
                       (msg/t :record/invalid) {:audit/record record}))

(defn ^{:stratum 0} invalid-range
  "`start` and `end` name no range."
  [start end]
  (anomaly/sub-anomaly :invalid-input :anomalies.audit-sink/invalid-range
                       (msg/t :range/invalid) {:range/start start :range/end end}))

(defn ^{:stratum 0} sequence-taken?
  "True when `answer` is a store's refusal: an entry is there already."
  [answer]
  (= :anomalies.audit-sink/sequence-taken (anomaly/subtype answer)))

(defn ^{:stratum 0} sequence-taken
  "An entry is already stored at `sequence`."
  [sequence]
  (anomaly/sub-anomaly :conflict :anomalies.audit-sink/sequence-taken
                       (msg/t :sequence/taken {:sequence sequence})
                       {:audit/sequence sequence}))

(defn ^{:stratum 0} store-unavailable
  "The entry store could not `operation` (`:read`, `:write` or
   `:confirm`) `file`, for reason `detail`."
  [operation file detail]
  (anomaly/sub-anomaly :unavailable :anomalies.audit-sink/store-unavailable
                       (msg/t :store/unavailable)
                       {:store/operation operation
                        :store/path (str file)
                        :store/detail detail}))

(defn ^{:stratum 0} invalid-directory
  "`dir` names no directory: it is neither a non-blank path nor a File."
  [dir]
  (anomaly/sub-anomaly :invalid-input :anomalies.audit-sink/invalid-directory
                       (msg/t :directory/invalid) {:store/directory dir}))

(comment
  (chain-broken 3 :chain/unlinked)
  (sequence-taken? (sequence-taken 3)))
