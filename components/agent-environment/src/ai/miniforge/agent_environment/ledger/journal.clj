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
(ns ai.miniforge.agent-environment.ledger.journal
  "A durable ledger store that keeps every revision. A key's entries form
   a chain of record files, one per revision, each naming the digest of
   the record before it (`ledger.chain`). A write appends the key's next
   record and never replaces one, so a read returns the last record's
   entry and every earlier revision stays on disk as written. A store
   verifies each record once, as it first reads it: a record rewritten,
   missing or out of place makes the key's ledger unavailable rather than
   reading as another history. `history` verifies a whole chain again."
  (:require
   [ai.miniforge.agent-environment.interface.ledger :as ledger]
   [ai.miniforge.agent-environment.ledger.chain :as chain]
   [ai.miniforge.agent-environment.ledger.chain-files :as chain-files]
   [ai.miniforge.agent-environment.ledger.codec :as codec]
   [ai.miniforge.agent-environment.ledger.disk :as disk]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} head
  "`k`'s verified chain head, nil for a key with no records, or the
   refusal. Extends the head `seen` holds for `k` over the records written
   since, and keeps the result."
  [seen dir k]
  (let [known (get @seen k)]
    (anomaly/let-ok [on-disk (chain-files/listing dir k (get known :chain/revision 0))
                     extended (chain/extended k known on-disk)]
      (when extended (swap! seen update k chain/later extended))
      extended)))

(defn- ^{:stratum 0} row
  "`k`'s entry and revision at chain head `current`, as the store protocol
   lists them."
  [k current]
  (if current
    {:ledger/key k :ledger/entry (:chain/entry current) :ledger/revision (:chain/revision current)}
    (assoc ledger/absent :ledger/key k)))

(defn ^{:stratum 0} history
  "Every record of `k`'s chain under `dir`, oldest first, the whole chain
   verified again from its first record; or the refusal for the first
   record that cannot be read, is missing, or does not link."
  [dir k]
  (anomaly/let-ok [on-disk (chain-files/listing dir k 0)
                   _ (chain/extended k nil on-disk)]
    (mapv (comp chain/hashed second) (:chain/records on-disk))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} written
  "Append `entry` as `k`'s next record while `revision` is still the
   chain's last; else the conflict a lost race returns, or the refusal.
   Runs under the key's lock."
  [seen dir k revision entry]
  (anomaly/let-ok [current (head seen dir k)]
    (if (not= revision (:chain/revision current))
      (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k})
      (anomaly/let-ok [record (chain/next-record k current entry)
                       _ (disk/publish-new! (chain-files/chain-file dir k (:ledger/revision record)) record)]
        (swap! seen update k chain/later (chain/head-of record (disk/bytes-digest (codec/encode record))))
        {:ledger/revision (:ledger/revision record)}))))

(defn- ^{:stratum 1} stored
  [seen dir k]
  (anomaly/let-ok [current (head seen dir k)]
    (select-keys (row k current) [:ledger/entry :ledger/revision])))

(defn- ^{:stratum 1} listed
  [seen dir]
  (anomaly/let-ok [ks (chain-files/chain-keys dir)]
    (let [heads (mapv (partial head seen dir) ks)]
      (or (first (filter anomaly/anomaly? heads))
          (mapv row ks heads)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  "The journal ledger store under `dir`."
  [dir]
  (let [dir (io/file dir)
        seen (atom {})]
    (reify ledger/LedgerStore
      (read-entry [_ k] (stored seen dir k))
      (write-entry! [_ k revision entry] (disk/with-lock dir k (partial written seen dir k revision entry)))
      (entries [_] (listed seen dir)))))
