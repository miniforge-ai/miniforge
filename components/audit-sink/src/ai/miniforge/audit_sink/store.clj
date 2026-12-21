;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.store
  "Where a chained sink keeps its entries' texts, one per sequence number."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.anomalies :as anomalies]))

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} EntryStore
  (entry-text [store sequence]
    "The text stored at `sequence`, nil when there is none, or an anomaly.")
  (store-new! [store sequence text]
    "Store `text` at `sequence` unless one is there. True, or an anomaly:
     `:anomalies.audit-sink/sequence-taken` when one is."))

(defn ^{:stratum 0} store-once!
  "Store `text` at `sequence`, or find it already there. True, or an
   anomaly: a different text there was stored without the checkpoint
   naming it, which breaks the chain."
  [store sequence text]
  (let [stored (store-new! store sequence text)]
    (if (anomalies/sequence-taken? stored)
      (let [found (entry-text store sequence)]
        (cond
          (= text found) true
          (anomaly/anomaly? found) found
          :else (anomalies/chain-broken sequence :chain/unclaimed)))
      stored)))

(comment
  (satisfies? EntryStore nil))
