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
(ns ai.miniforge.ledger-store.journal
  "A durable ledger store that keeps every revision as a chain of record
   files per key (`ledger-store.chain`). A write appends the key's next record
   and never replaces one, so a read returns the last record's entry and
   every earlier revision stays on disk. A record changed, missing or out
   of place makes the key's ledger unavailable rather than reading as
   another history. `history` verifies a whole chain again. Reads of a
   stored key hold its lock, and a write that fails once its record is
   linked removes it before letting go, so no read returns a write that
   was not acknowledged. If that removal fails, the store refuses the key
   until it is reopened."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.chain :as chain]
   [ai.miniforge.ledger-store.chain-files :as chain-files]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.ledger-store.store-identity :as identity]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} head
  "`k`'s verified chain head, nil for no records, or the refusal; extends
   and keeps the head `seen` holds for `k`."
  [seen dir k]
  (let [known (get @seen k)]
    (anomaly/let-ok [on-disk (chain-files/listing dir k (get known :chain/revision 0))
                     extended (chain-files/located dir k (chain/extended k known on-disk))]
      (when extended (swap! seen update k chain/later extended))
      extended)))

(defn- ^{:stratum 0} unwritten?
  "Whether `k` can be read as absent without its lock: it has no chain
   under `dir`, and this store never saw one that is now gone. An undone
   first append leaves the chain's directory, so an unsettled key is read
   under the lock."
  [seen dir k]
  (and (nil? (get @seen k)) (chain-files/unwritten? dir k)))

(defn- ^{:stratum 0} row
  "`k`'s entry and revision at chain head `current`, as the store lists them."
  [k current]
  (if current
    {:ledger/key k :ledger/entry (:chain/entry current) :ledger/revision (:chain/revision current)}
    (assoc ledger/absent :ledger/key k)))

(defn- ^{:stratum 0} verified-history
  "Every record of `k`'s chain under `dir`, oldest first, the whole chain
   verified again; or the refusal for the first record that does not hold.
   The listing reads later records lazily, so this runs under the lock."
  [dir k]
  (anomaly/let-ok [on-disk (chain-files/listing dir k 0)
                   _ (chain-files/located dir k (chain/extended k nil on-disk))]
    (mapv (comp chain/hashed second) (:chain/records on-disk))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} history
  "`verified-history` of `k` under `dir`, read holding the key's lock; no
   records, without the lock, for a key never written."
  [dir k]
  (let [dir (io/file dir)]
    (or (disk/key-refusal k)
        (if (chain-files/unwritten? dir k)
          []
          (disk/with-lock dir k (partial verified-history dir k))))))

(defn- ^{:stratum 1} written
  "Append `entry` as `k`'s next record while `revision` is still the
   chain's last; else a lost race's conflict, or the refusal. Holds the lock."
  [seen dir k revision entry]
  (anomaly/let-ok [current (head seen dir k)]
    (if (not= revision (:chain/revision current))
      (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k})
      (anomaly/let-ok [record (chain-files/located dir k (chain/next-record k current entry))
                       digest (disk/publish-new! (chain-files/chain-file dir k (:ledger/revision record)) record)]
        (swap! seen update k chain/later (chain/head-of record digest))
        {:ledger/revision (:ledger/revision record)}))))

(defn- ^{:stratum 1} stored
  [seen dir k]
  (anomaly/let-ok [current (head seen dir k)]
    (select-keys (row k current) [:ledger/entry :ledger/revision])))

(defn- ^{:stratum 1} listed
  [seen dir]
  (anomaly/let-ok [listed-keys (chain-files/chain-keys dir)]
    (let [ks (vec (distinct (concat listed-keys (keys @seen))))
          heads (mapv #(disk/with-lock dir % (partial head seen dir %)) ks)]
      (or (first (filter anomaly/anomaly? heads))
          (filterv :ledger/revision (mapv row ks heads))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  "The journal ledger store under `dir`."
  [dir]
  (let [dir (io/file dir)
        seen (atom {})
        unsettled-keys (atom #{})]
    (reify ledger/DurableLedger
      (durable? [_] true)
      ledger/PinnedStore
      (store-identity! [_ create?] (identity/identity! dir :journal create?))
      (probe-pinned! [_] (identity/probe! dir))
      ledger/LedgerStore
      (read-entry [_ k]
        (or (disk/key-refusal k)
            (if (unwritten? seen dir k)
              ledger/absent
              (disk/with-lock dir k (partial disk/settled unsettled-keys k (partial stored seen dir k))))))
      (write-entry! [_ k revision entry]
        (or (disk/key-refusal k)
            (disk/with-lock dir k (partial disk/settled unsettled-keys k (partial written seen dir k revision entry)))))
      (entries [_] (disk/settled-listing unsettled-keys (listed seen dir))))))
