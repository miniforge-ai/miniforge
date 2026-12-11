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
   [ai.miniforge.agent-environment.interface :as agent-environment]
   [ai.miniforge.audit-sink.conformance :as conformance]
   [ai.miniforge.audit-sink.memory :as memory]
   [ai.miniforge.audit-sink.sink :as sink]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} memory-sink-id
  "The sink id of a sink held in memory."
  "memory")

(defn ^{:stratum 0} memory-entries
  "An empty entry store held in memory, for tests and fake-backed runs."
  []
  (memory/create))

(defn ^{:stratum 0} chained-sink
  "The sink `sink-id` over `entries` and `ledger`, whose checkpoint is
   kept under the ledger key `[:audit-sink sink-id]`. A durable ledger
   takes a string, keyword, UUID or integer `sink-id`."
  [entries ledger sink-id]
  (sink/->ChainedSink entries ledger (sink/ledger-key sink-id)))

(defn ^{:stratum 0} run-conformance
  "Run the checks every audit sink adapter must pass against targets from
   `:make-target` (`conformance/run` says what a target holds). Returns one
   `{:check/id :check/outcome :check/detail}` per check; only
   `:check/passed` counts, and a check the target gives no hook for is
   `:check/unrun`."
  [opts]
  (conformance/run opts))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} memory-sink
  "An empty sink held in memory, entries and checkpoint alike."
  []
  (chained-sink (memory-entries) (agent-environment/memory-ledger) memory-sink-id))

(comment
  (require '[ai.miniforge.audit-sink.interface.protocol :as protocol])
  (let [sink (memory-sink)]
    (protocol/append! sink {:event :start})
    (protocol/read-range sink 1 nil)))
