;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-conformance
  "The checks every publication storage must pass (hosting-target contract,
   need 3): what `interface.protocols.publication-storage` promises. Each
   check uses ids of its own, so a target may hold other records."
  (:require
   [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
   [ai.miniforge.artifact.publication-conformance.trial :as t]
   [ai.miniforge.conformance.interface :as conformance]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unstored-absent
  "An id nothing is stored under reads as nil and is not listed."
  [{:keys [storage]}]
  (let [id (random-uuid)
        read (t/outcome (storage/read-record storage id))
        listed (t/times-listed storage [id])
        detail {:read read :listed listed}]
    [(= {:read :nothing :listed [0]} detail) detail]))

(defn ^{:stratum 0} read-back
  "Records read back byte for byte and are listed once each, the largest
   miniforge stores included. They stay the same when the caller changes an
   array it stored or read."
  [{:keys [storage]}]
  (let [records (zipmap (repeatedly random-uuid) [(t/record 1) (t/largest-record)])
        created (mapv (partial t/create-from-copy! storage) records)
        read? (mapv (partial t/read-and-clear! storage) records)
        read-again? (mapv (partial t/read-and-clear! storage) records)
        listed (t/times-listed storage (keys records))
        detail {:created created :read? read? :read-again? read-again? :listed listed}]
    [(= {:created [:created :created] :read? [true true] :read-again? [true true] :listed [1 1]} detail)
     detail]))

(defn ^{:stratum 0} rewrite-refused
  "The same record stored again under its id, and then another one, are
   each answered `:exists` and change nothing."
  [{:keys [storage]}]
  (let [id (random-uuid)
        records [(t/record 1) (t/record 1) (t/record 2)]
        answers (mapv #(t/outcome (storage/create-record! storage id %)) records)
        kept? (t/same? (first records) (storage/read-record storage id))
        listed (t/times-listed storage [id])
        detail {:answers answers :kept? kept? :listed listed}]
    [(= {:answers [:created :exists :exists] :kept? true :listed [1]} detail) detail]))

(defn ^{:stratum 0} one-creator-wins
  "Of many callers storing under one id at once, one is answered `:created`
   and its record is the one stored. The rest are answered `:exists`. Half
   of them use a reopened storage when the target can open one. Nothing is
   read back unless every caller was answered so: one still storing may
   hold what a read would wait for."
  [{:keys [storage reopen]}]
  (let [storages (cond-> [storage] reopen (conj (reopen)))
        id (random-uuid)
        answers (t/race storages id)
        tally (frequencies (map peek answers))
        answered? (= t/one-winner tally)
        [[winner]] (filter (comp #{:created} peek) answers)
        winner-read? (when answered? (t/reads? storages id winner))
        detail {:answers tally :winner-read? winner-read?}]
    [(and answered? (every? true? winner-read?)) detail]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run
  [{:keys [make-target]}]
  (conformance/run [[:check/unstored-record-absent unstored-absent]
                    [:check/records-read-back read-back]
                    [:check/rewrite-refused rewrite-refused]
                    [:check/one-creator-wins one-creator-wins]]
                   make-target))

(comment
  (run {:make-target (constantly {})}))
