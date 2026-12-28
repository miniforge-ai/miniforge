;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.ledger-store.file
  "A durable ledger store: one record file per key under a directory. A
   write holds the key's lock, checks the stored revision, and returns only
   once the new record is on stable storage, so a controller started later,
   in this process or another, reads every acknowledged write. A write that
   fails once its record is in place puts the previous record back before
   it lets go of the lock, and reads of a stored key hold the lock, so no
   read returns a write that was not acknowledged. If that undo fails, the
   store refuses the key until it is reopened."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.ledger-store.store-identity :as identity]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [ai.miniforge.ledger-store.validation :as validation]
   [ai.miniforge.ledger-store.write-probe :as probe]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} listed
  [dir]
  (anomaly/let-ok [files (disk/record-files dir)]
    (let [records (mapv #(disk/with-record-lock % (partial disk/read-record %)) files)]
      (or (first (filter anomaly/anomaly? records)) (filterv :ledger/revision records)))))

(defn- ^{:stratum 0} stored-record
  "`k`'s record read holding its lock; or the absent record, without the
   lock, when `k` has no record file, so reading unwritten keys adds no files."
  [unsettled-keys dir k]
  (let [file (disk/record-file dir k)]
    (if (disk/missing? file)
      (disk/settled unsettled-keys k (constantly ledger/absent))
      (disk/with-lock dir k (partial disk/settled unsettled-keys k (partial disk/read-record file))))))

(defn- ^{:stratum 0} written
  "Publish `entry` as `k`'s next record while `revision` is still the
   stored one and the record reads back as written; else the conflict a
   lost race returns, or the refusal. Runs under the key's lock."
  [dir k revision entry expected]
  (let [target (disk/record-file dir k)
        stored (disk/read-record target)]
    (cond
      (anomaly/anomaly? stored) stored
      (not= k (get stored :ledger/key k)) (disk/misplaced k target)
      (or (not= revision (:ledger/revision stored))
          (and expected (not (validation/same-row? expected (select-keys stored [:ledger/entry :ledger/revision])))))
      (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k})
      :else
      (let [next-revision ((fnil inc 0) revision)
            record {:ledger/key k :ledger/entry entry :ledger/revision next-revision}]
        (anomaly/let-ok [_ (disk/round-trip-failure target record)
                         _ (disk/publish! dir target record stored)]
          {:ledger/revision next-revision})))))

(defn- ^{:stratum 0} confirmed [dir k expected]
  (let [file (disk/record-file dir k)
        exact? #(= (assoc expected :ledger/key k) (select-keys % [:ledger/key :ledger/entry :ledger/revision]))
        conflict (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k})]
    (anomaly/let-ok [before (disk/read-record file)]
      (if (exact? before)
        (anomaly/let-ok [_ (disk/confirm-file! file)
                         stored (disk/read-record file)]
          (if (exact? stored) expected conflict))
        conflict))))

;------------------------------------------------------------------------------ Layer 1

(defrecord ^{:stratum 1} FileLedger [dir unsettled-keys]
  ledger/DurableLedger
  (durable? [_] true)
  ledger/PinnedStore
  (store-identity! [_ create?] (identity/identity! dir :file create?))
  (probe-pinned! [_] (identity/probe! dir))
  ledger/LedgerStore
  (read-entry [_ k]
    (anomaly/let-ok [_ (disk/key-refusal k)
                     stored (stored-record unsettled-keys dir k)]
      (if (= k (get stored :ledger/key k))
        (select-keys stored [:ledger/entry :ledger/revision])
        (disk/misplaced k (disk/record-file dir k)))))
  (write-entry! [_ k revision entry]
    (or (disk/key-refusal k)
        (disk/with-lock dir k (partial disk/settled unsettled-keys k (partial written dir k revision entry nil)))))
  (entries [_] (disk/settled-listing unsettled-keys (listed dir)))
  ledger/ReplaceEntry
  (replace-entry! [_ k row entry]
    (let [expected (when (map? row) (into {} row))
          revision (:ledger/revision expected)]
      (or (disk/key-refusal k)
          (if (pos-int? revision)
            (let [write (partial written dir k revision entry expected)]
              (disk/with-lock dir k (partial disk/settled unsettled-keys k write)))
            (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k})))))
  ledger/ConfirmEntry
  (confirm-entry! [_ k expected]
    (or (disk/key-refusal k)
        (disk/with-lock dir k (partial disk/settled unsettled-keys k (partial confirmed dir k expected)))))
  ledger/WriteProbe
  (probe-write! [this key] (probe/check! this key)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  [dir]
  (->FileLedger (io/file dir) (atom #{})))
