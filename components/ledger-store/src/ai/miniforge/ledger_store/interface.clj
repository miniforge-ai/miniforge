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
(ns ai.miniforge.ledger-store.interface
  "API surface class 1: ledger stores behind the `LedgerStore` port
   (`interface.protocol`). A memory store for tests; a file store keeping
   one record per key; a journal store keeping every revision as a hash
   chain; export and restore of a store's entries and of a journal's
   history. Functions return a value or an anomaly; none throws. The
   anomaly keywords keep the names they had in agent-environment, where
   these stores began."
  (:require
   [ai.miniforge.ledger-store.conformance :as conformance]
   [ai.miniforge.ledger-store.conformance.trial :as trial]
   [ai.miniforge.ledger-store.file :as file]
   [ai.miniforge.ledger-store.interface.protocol :as protocol]
   [ai.miniforge.ledger-store.history-transfer :as history-transfer]
   [ai.miniforge.ledger-store.journal :as journal]
   [ai.miniforge.ledger-store.pinned :as pinned]
   [ai.miniforge.ledger-store.memory :as memory]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [ai.miniforge.ledger-store.transfer :as transfer]
   [ai.miniforge.ledger-store.validation :as v]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} durable? [store]
  (and (satisfies? protocol/DurableLedger store) (protocol/durable? store)))

(defn ^{:stratum 0} memory-ledger
  "An empty ledger store held in memory. It does not survive its process:
   use it for tests and fakes only."
  []
  (memory/create))

(defn ^{:stratum 0} file-ledger
  "A durable ledger store keeping one record file per key under `dir`,
   created on first write. A write returns only once its record is on
   stable storage, and a read returns only acknowledged writes: reading a
   stored key holds its lock, so it needs write access to `dir`. Stores in
   any process sharing `dir` share its entries. Instants in entries read
   back as Instants. Each write replaces the key's record;
   `journal-ledger` keeps every revision. A key is a vector of UUIDs,
   strings, keywords and integers other than BigInts that reads back as
   written; any other is refused as invalid input, since its file name
   could be another key's."
  [dir]
  (or (v/check v/LocalPath dir) (file/create dir)))

(defn ^{:stratum 0} journal-ledger
  "A durable ledger store under `dir` that keeps every revision as a
   hash-chained series of record files per key, appended and never
   replaced. Stores sharing `dir` share its entries, as with `file-ledger`,
   refuse the same keys, and read only acknowledged writes, under the key's
   lock; a record changed, missing or out of place makes that key's ledger
   unavailable."
  [dir]
  (or (v/check v/LocalPath dir) (journal/create dir)))

(defn ^{:stratum 0} pin-store
  "Guard ledger operations against changes to an acknowledged durable generation."
  [ledger identity]
  (pinned/create ledger identity))

(defn ^{:stratum 0} ledger-history
  "Every revision of key `k` in the journal ledger under `dir`, oldest
   first, as records with `:history/previous` and `:history/hash`, the
   whole chain verified; or the refusal naming the first record that does
   not hold."
  [dir k]
  (or (v/check v/LocalPath dir) (journal/history dir k)))

(defn ^{:stratum 0} store-failure
  "`result`, a store's anomaly for key `k` (nil for a listing), as the
   ledger reports it: unchanged when it carries `ledger-conflict` or
   `ledger-unavailable`; otherwise `ledger-unavailable` with `result` kept
   under `:ledger/store-anomaly`."
  [result k]
  (refusal/store-failure result k))

(defn ^{:stratum 0} export-ledger!
  "Write every entry in ledger store `store` to `file`, one EDN document
   forced to stable storage, with a digest of its records. Stop every
   writer to `store` first: an entry written after the export is not in
   it. Keep `file` out of every file ledger's directory, whose `.edn` files
   that store reads as its records. `misplaced?`, given `{:ledger/key
   :ledger/entry}`, is true for an entry its reader would not read under
   that key; such an entry is not exported. Returns
   `{:ledger-export/count n :ledger-export/digest d}`, or a ledger anomaly:
   the store's own, or one for an entry misplaced or with no single EDN
   form to write or digest."
  [store file misplaced?]
  (or (v/check v/LedgerStore store v/LocalPath file v/Placement misplaced?)
      (transfer/export! store file misplaced?)))

(defn ^{:stratum 0} restore-ledger!
  "Restore the export in `file` into ledger store `store`, overwriting
   nothing. Every record is checked and every key read before the first
   write, so nothing is written when the export cannot be read, was
   changed after export, or holds an entry `misplaced?` places under
   another key (`ledger-export-invalid`); when `store` holds another entry
   for one of its keys (`ledger-restore-conflict`); or when `store` cannot
   answer. A key already holding the same entry is written again, so every
   key a restore reports was acknowledged by `store` in that restore.
   Returns `{:ledger-restore/written [k] :ledger-restore/unchanged [k]}`. A
   write the store refuses returns its anomaly carrying both lists so far,
   and restoring the same export again finishes the job."
  [store file misplaced?]
  (or (v/check v/LedgerStore store v/LocalPath file v/Placement misplaced?)
      (transfer/restore! store file misplaced?)))

(defn ^{:stratum 0} export-ledger-history!
  "Write every key's history in the journal ledger under `dir` to `file`:
   each chain's records as stored, oldest first, with a digest over them
   all, each chain verified whole first. Entries are copied as the journal
   holds them; restore checks them. Stop every writer to `dir` first, and
   keep `file` out of `dir`, which the journal reads as chains. Returns
   `{:ledger-history/keys n :ledger-history/records m
   :ledger-history/digest d}`, or the refusal for a chain that does not
   verify or a directory that cannot be read."
  [dir file]
  (or (v/check v/LocalPath dir v/LocalPath file) (history-transfer/export! dir file)))

(defn ^{:stratum 0} restore-ledger-history!
  "Replay the history export in `file` into the journal ledger under `dir`,
   every writer to `dir` stopped first: append the records `dir` lacks as
   the same bytes, keeping digests and links, after confirming those it
   held are on stable storage. Nothing is written for an export that
   cannot be trusted, a record `misplaced?` places under another key among
   them (`ledger-export-invalid`, naming key and revision where one
   applies), for a `dir` holding a record that differs from the export's,
   or more of them (`ledger-restore-conflict`, each key and revision under
   `:ledger-history/conflicts`), or for a `dir` a journal would refuse.
   Returns `{:ledger-history/written [k] :ledger-history/unchanged [k]}`; a
   refused write returns its anomaly with both lists so far, and restoring
   again finishes the job."
  [dir file misplaced?]
  (or (v/check v/LocalPath dir v/LocalPath file v/Placement misplaced?)
      (history-transfer/restore! dir file misplaced?)))

(def ^{:stratum 0} write-refused
  "What a `run-conformance` hook returns when the target refused the
   write."
  trial/refused)

(defn ^{:stratum 0} run-conformance
  "Run the checks every ledger store must pass. `:make-target` makes a
   target for each check, a map whose `:store` is the store. Three optional
   hooks. `:reopen` opens another store over the same storage, as after a
   restart or in another process. `:disconnect!` cuts the target's stores
   off from their storage. `:write-as-other!` takes a key, a revision and
   an entry, and tries that write as an identity that is not miniforge's.
   It returns `write-refused` when the target refused it. Returns one
   `{:check/id :check/outcome :check/detail}` per check. Only
   `:check/passed` counts. A check whose hook the target lacks is
   `:check/unrun`."
  [opts]
  (conformance/run opts))
