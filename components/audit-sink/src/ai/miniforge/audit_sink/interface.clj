;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.interface
  "API surface class 1 (in-process: protocols and EDN values). Audit
   sinks (hosting-target contract, need 5), used through `interface.protocol`.
   A chained sink keeps entries in an entry store and its checkpoint in a
   `LedgerStore`. It detects a rewritten, missing or deleted entry on read;
   an identity that can write both stores can defeat it."
  (:require
   [ai.miniforge.audit-sink.conformance :as conformance]
   [ai.miniforge.audit-sink.conformance.checks :as checks]
   [ai.miniforge.audit-sink.directory :as directory]
   [ai.miniforge.audit-sink.directory.files :as files]
   [ai.miniforge.audit-sink.memory :as memory]
   [ai.miniforge.audit-sink.sink :as sink]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} memory-sink-id
  "The sink id of a sink held in memory."
  "memory")

(defn ^{:stratum 0} memory-entries
  "An empty entry store held in memory, for tests and fake-backed runs."
  []
  (memory/create))

(defn ^{:stratum 0} directory-entries
  "An entry store in directory `dir` on local disk, a non-blank path or a
   File, made on the first write; invalid input otherwise. Each entry is
   its own file, linked into place whole and never replaced, so the
   filesystem must support hard links. A sink over it detects tampering
   on read. Whoever can write both `dir` and the sink's ledger can defeat
   that."
  [dir]
  (directory/create dir))

(defn ^{:stratum 0} directory-entry-file
  "The file that holds entry `sequence` of the `directory-entries` in
   `dir`, for the hooks of `run-conformance` that tamper with it."
  [dir sequence]
  (files/entry-file (io/file dir) sequence))

(defn ^{:stratum 0} chained-sink
  "The sink `sink-id` over `entries` and `ledger`, whose checkpoint is
   kept under the ledger key `[:audit-sink sink-id]`. A durable ledger
   takes a string, keyword, UUID or integer `sink-id`."
  [entries ledger sink-id]
  (sink/->ChainedSink entries ledger (sink/ledger-key sink-id)))

(def ^{:stratum 0} tamper-refused
  "What a `run-conformance` hook returns when the target's storage refused
   the change, as a retention lock does."
  checks/refused)

(defn ^{:stratum 0} run-conformance
  "Run the checks every audit sink adapter must pass. `:make-target` makes
   a fresh target for each check: a map whose `:open` opens a sink over
   the target's storage. Calling `:open` again opens another sink over the
   same storage, as after a restart. Two optional hooks tamper with what
   is stored. `:rewrite!` takes a sequence number and a record, and stores
   in that entry's place the entry the adapter would write for the record,
   linked to the entry before. `:delete!` takes a sequence number and
   removes that entry. A hook returns `tamper-refused` when the storage
   refused the change; any other return means it was made. A detection
   check passes when the read after the tampering and a restart is a
   `chain-broken` anomaly, or, after a refusal, still gives back every
   record. Returns one `{:check/id :check/outcome :check/detail}` per
   check. Only `:check/passed` counts. A check whose hook the target lacks
   is `:check/unrun`. One that throws, in making its target or after, is
   `:check/failed`."
  [opts]
  (conformance/run opts))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} memory-sink
  "An empty sink held in memory, entries and checkpoint alike."
  []
  (chained-sink (memory-entries) (ledger-store/memory-ledger) memory-sink-id))

(comment
  (require '[ai.miniforge.audit-sink.interface.protocol :as protocol])
  (let [sink (memory-sink)]
    (protocol/append! sink {:event :start})
    (protocol/read-range sink 1 nil)))
