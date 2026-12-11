;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.append
  "Appending a record: store any entry the checkpoint holds pending, then,
   unless an entry is already stored there, claim the next sequence number
   in the checkpoint and store the record's entry there. A lost race to
   store a pending entry starts the append again; a lost race for the claim
   returns the ledger's conflict; a failure to store the entry after the
   claim returns `append-pending`."
  (:require
   [ai.miniforge.agent-environment.interface.ledger :as ledger]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.anomalies :as anomalies]
   [ai.miniforge.audit-sink.checkpoint :as checkpoint]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} claim!
  "Name `record`'s entry pending in the checkpoint read as `found`, then
   store it. Its receipt, or an anomaly: a lost race for the claim gives
   the ledger's conflict, and a failure after the claim `append-pending`
   (see `checkpoint/own-receipt`)."
  [entries ledger k found record]
  (let [claimed (checkpoint/with-pending (:ledger/entry found) record)
        written (ledger/write-entry! ledger k (:ledger/revision found) claimed)]
    (if (anomaly/anomaly? written)
      written
      (let [settled (checkpoint/settle! entries ledger k (assoc written :ledger/entry claimed))]
        (checkpoint/own-receipt claimed settled)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} append-step!
  "One try at appending `record` under ledger key `k`: its receipt, an
   anomaly, or `checkpoint/retry` after storing an entry left pending."
  [entries ledger k record]
  (let [found (ledger/read-entry ledger k)
        current (:ledger/entry found)]
    (cond
      (anomaly/anomaly? found) found
      (not (checkpoint/readable? current)) (anomalies/checkpoint-unreadable current)
      (:audit/pending current) (checkpoint/retry-unless-failed (checkpoint/settle! entries ledger k found))
      :else (or (checkpoint/claim-blocker entries ledger k found)
                (claim! entries ledger k found record)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} append-entry!
  "Append `record` under ledger key `k`, after storing any entry left
   pending. Its receipt, or an anomaly: a lost race for the claim gives the
   ledger's conflict, to retry; `append-pending` means the record is
   claimed and must not be appended again."
  [entries ledger k record]
  (loop []
    (let [answer (append-step! entries ledger k record)]
      (if (= checkpoint/retry answer) (recur) answer))))

(comment
  (require '[ai.miniforge.audit-sink.memory :as memory]
           '[ai.miniforge.agent-environment.interface :as agent-environment])
  (append-entry! (memory/create) (agent-environment/memory-ledger) [:audit-sink "repl"] {:event :start}))
