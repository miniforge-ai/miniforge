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
   [ai.miniforge.conformance.interface :as conformance])
  (:import
   [java.util Arrays]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unstored-absent
  "An id nothing is stored under reads as nil and is not listed."
  [{:keys [storage]}]
  (let [id (random-uuid)
        detail {:read (t/outcome (storage/read-record storage id))
                :listed (t/times-listed storage [id])}]
    [(= {:read :nothing :listed [0]} detail) detail]))

(defn ^{:stratum 0} read-back
  "Records read back byte for byte and are listed once each, the largest
   miniforge stores included. They stay the same when the caller changes an
   array it stored or read."
  [{:keys [storage]}]
  (let [records (zipmap (repeatedly random-uuid) [(t/record 1) (t/largest-record)])
        created (mapv (fn [[id record]]
                        (let [given (aclone ^bytes record)
                              answer (storage/create-record! storage id given)]
                          (Arrays/fill given (byte 0))
                          (t/outcome answer)))
                      records)
        read? (fn [[id record]]
                (let [read (storage/read-record storage id)
                      same? (t/same? record read)]
                  (when same? (Arrays/fill ^bytes read (byte 0)))
                  same?))
        detail {:created created
                :read? (mapv read? records)
                :read-again? (mapv read? records)
                :listed (t/times-listed storage (keys records))}]
    [(= {:created [:created :created] :read? [true true] :read-again? [true true] :listed [1 1]} detail)
     detail]))

(defn ^{:stratum 0} rewrite-refused
  "The same record stored again under its id, and then another one, are
   each answered `:exists` and change nothing."
  [{:keys [storage]}]
  (let [id (random-uuid)
        records [(t/record 1) (t/record 1) (t/record 2)]
        detail {:answers (mapv #(t/outcome (storage/create-record! storage id %)) records)
                :kept? (t/same? (first records) (storage/read-record storage id))
                :listed (t/times-listed storage [id])}]
    [(= {:answers [:created :exists :exists] :kept? true :listed [1]} detail) detail]))

(defn ^{:stratum 0} one-creator-wins
  "Of many callers storing under one id at once, one is answered `:created`
   and its record is the one stored. The rest are answered `:exists`. Half
   of them use a reopened storage when the target can open one."
  [{:keys [storage reopen]}]
  (let [storages (cond-> [storage] reopen (conj (reopen)))
        id (random-uuid)
        answers (t/race storages id)
        [[winner]] (filter (comp #{:created} peek) answers)
        detail {:answers (frequencies (map peek answers))
                :winner-read? (mapv #(t/same? winner (storage/read-record % id)) storages)}]
    [(and (= {:created 1 :exists (dec t/creators)} (:answers detail)) (every? true? (:winner-read? detail)))
     detail]))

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
          holds (fn [s]
                  [(t/same? (t/record 1) (storage/read-record s id))
                   (t/times-listed s [id])
                   (t/outcome (storage/create-record! s id (t/record 2)))
                   (t/same? (t/record 1) (storage/read-record s id))])
          detail {:before before :created created :open-before (holds early) :open-after (holds (reopen))}
          held [true [1] :exists true]]
      [(= {:before :nothing :created :created :open-before held :open-after held} detail) detail])))

(defn ^{:stratum 0} cut-off-unavailable
  "A storage that cannot reach its records gives an anomaly for each call,
   one opened since included. A stored record never reads as absent, nor a
   listing as empty. Nil when the target has no `disconnect!`."
  [{:keys [storage reopen disconnect!]}]
  (when disconnect!
    (let [id (random-uuid)
          created (t/outcome (storage/create-record! storage id (t/record 1)))
          _ (disconnect!)
          storages (cond-> [storage] reopen (conj (reopen)))
          answers (mapv (fn [s] (mapv t/outcome [(storage/read-record s id)
                                                 (storage/record-ids s)
                                                 (storage/create-record! s id (t/record 1))
                                                 (storage/create-record! s (random-uuid) (t/record 1))]))
                        storages)]
      [(and (= :created created) (every? #{[:anomaly :anomaly :anomaly :anomaly]} answers))
       {:created created :answers answers}])))

(defn ^{:stratum 0} others-refused
  "Another identity can neither replace a record nor store one. Nil when
   the target has no `write-as-other!`."
  [{:keys [storage write-as-other!]}]
  (when write-as-other!
    (let [[id unused] (repeatedly random-uuid)
          detail {:created (t/outcome (storage/create-record! storage id (t/record 1)))
                  :rewrite-refused? (= t/refused (write-as-other! id (t/record 2)))
                  :kept? (t/same? (t/record 1) (storage/read-record storage id))
                  :creation-refused? (= t/refused (write-as-other! unused (t/record 2)))
                  :unused (t/outcome (storage/read-record storage unused))}]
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
