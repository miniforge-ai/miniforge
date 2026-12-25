;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-conformance
  "The checks every publication storage must pass (hosting-target contract,
   need 3): what `interface.protocols.publication-storage` promises, and
   refusal of other identities. Each check uses ids of its own, so a
   target may hold other records."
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

(defn ^{:stratum 0} survives-restart
  "A stored record is there in a storage opened after it was stored, as by
   a restart, and in one that was open and had found nothing. Neither lets
   the record be replaced. Nil when the target has no `reopen`."
  [{:keys [storage reopen]}]
  (when reopen
    (let [id (random-uuid)
          early (reopen)
          before (t/outcome (storage/read-record early id))
          created (t/outcome (storage/create-record! storage id (t/record 1)))
          open-before (t/holding early id)
          open-after (t/holding (reopen) id)
          detail {:before before :created created :open-before open-before :open-after open-after}
          held [true [1] :exists true]]
      [(= {:before :nothing :created :created :open-before held :open-after held} detail) detail])))

(defn ^{:stratum 0} cut-off-unavailable
  "A storage that cannot reach its records gives an anomaly for each call,
   one opened since included. A stored record never reads as absent, nor a
   listing as empty. The record is read and listed first, so a storage
   that answers from what it read before is found too; what those answered
   is evidence only, as other checks judge it. Nil when the target has no
   `disconnect!`."
  [{:keys [storage reopen disconnect!]}]
  (when disconnect!
    (let [id (random-uuid)
          created (t/outcome (storage/create-record! storage id (t/record 1)))
          read? (t/same? (t/record 1) (storage/read-record storage id))
          listed (t/times-listed storage [id])
          _ (disconnect!)
          storages (cond-> [storage] reopen (conj (reopen)))
          answers (mapv #(t/cut-off-answers % id) storages)]
      [(and (= :created created) (every? #{[:anomaly :anomaly :anomaly :anomaly]} answers))
       {:created created :read? read? :listed listed :answers answers}])))

(defn ^{:stratum 0} others-refused
  "Another identity can neither replace a record nor store one. Nil when
   the target has no `write-as-other!`."
  [{:keys [storage write-as-other!]}]
  (when write-as-other!
    (let [[id unused] (repeatedly random-uuid)
          created (t/outcome (storage/create-record! storage id (t/record 1)))
          rewrite-refused? (= t/refused (write-as-other! id (t/record 2)))
          kept? (t/same? (t/record 1) (storage/read-record storage id))
          creation-refused? (= t/refused (write-as-other! unused (t/record 2)))
          unused-read (t/outcome (storage/read-record storage unused))
          detail {:created created :rewrite-refused? rewrite-refused? :kept? kept?
                  :creation-refused? creation-refused? :unused unused-read}]
      [(= {:created :created :rewrite-refused? true :kept? true :creation-refused? true :unused :nothing} detail)
       detail])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run
  [{:keys [make-target]}]
  (conformance/run [[:check/unstored-record-absent unstored-absent]
                    [:check/records-read-back read-back]
                    [:check/rewrite-refused rewrite-refused]
                    [:check/one-creator-wins one-creator-wins]
                    [:check/records-survive-a-restart survives-restart]
                    [:check/cut-off-storage-is-an-anomaly cut-off-unavailable]
                    [:check/write-refused-to-others others-refused]]
                   make-target))

(comment
  (run {:make-target (constantly {})}))
