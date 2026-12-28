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
(ns ai.miniforge.ledger-store.interface.protocol
  "API surface class 1: where a caller keeps its ledger, one entry per key
   under a store-assigned revision. Callers sharing a store rely on three
   guarantees: (1) a write succeeds only while
   the revision it names (nil: no entry) is still the key's, so two writes
   naming one revision cannot both succeed; (2) a read returns the latest
   acknowledged write, and a durable store acknowledges only what survives
   its own restart; (3) a key's revisions only grow. Operations return data:
   a lost race is a `:anomalies.agent-environment/ledger-conflict` anomaly,
   a store that cannot answer `:anomalies.agent-environment/ledger-unavailable`.
   The anomaly keywords keep the names they had in agent-environment.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} absent
  "What `read-entry` returns for a key with no entry."
  {:ledger/entry nil :ledger/revision nil})

(defprotocol ^{:stratum 0} LedgerStore
  (read-entry [store k]
    "`{:ledger/entry entry-or-nil :ledger/revision n-or-nil}` for key `k`.")
  (write-entry! [store k revision entry]
    "Store `entry` under `k` when `revision` is still the key's revision.
     Returns `{:ledger/revision n}`, the revision the write created.")
  (entries [store]
    "Every key with an entry: `[{:ledger/key :ledger/entry :ledger/revision}]`."))

(defprotocol ^{:stratum 0} DurableLedger
  (durable? [store]
    "True for a store that acknowledges only durable writes."))

(defprotocol ^{:stratum 0} WriteProbe
  (probe-write! [store key]
    "Return true when the reserved key advances. Implement only on adapters
     that keep bounded history for repeated probes."))

(defprotocol ^{:stratum 0} ConfirmEntry
  (confirm-entry! [store key expected]
    "Force the exact previously read entry and revision to stable storage.
     Return the checked value, or an anomaly if it changed or cannot be confirmed."))

(defprotocol ^{:stratum 0} PinnedStore
  (store-identity! [store create?]
    "Read the durable physical store identity, initializing it only when requested.")
  (probe-pinned! [store]
    "Force a bounded write in the store root without adding a ledger entry."))

(defprotocol ^{:stratum 0} ReplaceEntry
  (replace-entry! [store key expected entry]
    "Replace an existing record only if both its value and revision still
     match the entire read-entry result under the write lock. Return the
     new revision as for write-entry!, or a conflict on any mismatch."))
