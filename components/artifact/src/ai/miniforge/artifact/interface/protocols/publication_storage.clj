;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.interface.protocols.publication-storage
  "API surface class 1 (in-process: protocols and EDN values). Where
   published artifacts are stored (hosting-target contract, need 3). An
   adapter stores bytes it cannot change and does not read. Encoding,
   checksums and the comparison of contents stay with `artifact/publish!`.
   Operations return anomalies as data and do not throw.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} PublicationStorage
  (create-record! [storage id record]
    "Store the byte array `record`, at most 16 MiB, under the UUID `id`
     unless something is stored there. `:created`, or `:exists` when
     something was. Either one means that what is stored under `id` lasts
     through a crash. Of callers racing for one id, one gets `:created`.
     After an anomaly `record` may be stored or not, unless its data gives
     either answer as `:publication/stored`.")
  (read-record [storage id]
    "The byte array stored under `id`, nil only when nothing is, or an
     anomaly. Reads what is stored, not a cache.")
  (record-ids [storage]
    "The ids of all stored records as a vector, in any order, or an anomaly
     when one of them cannot be named."))

(comment
  (satisfies? PublicationStorage nil))
