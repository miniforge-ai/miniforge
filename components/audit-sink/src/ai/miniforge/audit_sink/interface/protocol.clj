;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.interface.protocol
  "API surface class 1 (in-process: protocols and EDN values). The audit
   sink port (hosting-target contract, need 5): where miniforge keeps the
   records it must hold outside its process. A sink numbers records from 1
   and must refuse a rewrite or deletion, or detect it on read. Operations
   return anomalies as data and do not throw.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} AuditSink
  (append! [sink record]
    "Append `record`, a map that EDN reads back equal. Returns its receipt,
     `{:audit/sequence n :audit/digest hex}`, or an anomaly. Two appends at
     once may leave one with a conflict anomaly, to retry. An
     `:anomalies.audit-sink/append-pending` anomaly means the record is
     claimed but its entry is not stored yet: the next append stores it
     first, so do not append the record again. Its data holds the receipt
     the record gets, `:audit/receipt`, and the failure, `:audit/cause`.
     An `:anomalies.audit-sink/append-unknown` anomaly, with the same data,
     means the claim's write failed and whether it was written is not
     known. Do not append it again yet: once an append that began after this
     answer succeeds (not one already running), read the entry at the
     receipt's sequence. The receipt's digest there means the record, or a
     byte-identical one, is stored; any other means append it again.")
  (read-range [sink start end]
    "The entries numbered from `start` up to, not including, `end` (nil:
     through the newest), after checking the whole chain:
     `[{:audit/sequence :audit/digest :audit/record}]`. A rewritten or
     missing entry gives a `:anomalies.audit-sink/chain-broken` anomaly."))

(comment
  (satisfies? AuditSink nil))
