;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.memory
  "An entry store held in memory, for tests and fake-backed runs. Its
   `texts` atom is open, so tests can rewrite or delete an entry."
  (:require
   [ai.miniforge.audit-sink.anomalies :as anomalies]
   [ai.miniforge.audit-sink.store :as store]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} MemoryEntries [texts]
  store/EntryStore
  (entry-text [_ sequence] (get @texts sequence))
  (store-new! [_ sequence text]
    (let [[before] (swap-vals! texts #(if (contains? % sequence) % (assoc % sequence text)))]
      (if (contains? before sequence)
        (anomalies/sequence-taken sequence)
        true))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create
  []
  (->MemoryEntries (atom {})))

(comment
  (store/store-new! (create) 1 "{}"))
