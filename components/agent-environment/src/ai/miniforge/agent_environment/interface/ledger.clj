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
(ns ai.miniforge.agent-environment.interface.ledger
  "API surface class 1, kept for compatibility. The `LedgerStore` port moved
   to the ledger-store component (`ai.miniforge.ledger-store.interface.protocol`);
   this namespace names the same protocol, its three functions and `absent`,
   so code written against it compiles and runs unchanged. `reify`,
   `defrecord` and `extend-protocol` through `LedgerStore` implement the one
   protocol, and `satisfies?` through it sees every implementation. New code
   uses ledger-store."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as protocol]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} absent
  "What `read-entry` returns for a key with no entry."
  protocol/absent)

(def ^{:stratum 0} LedgerStore
  "ledger-store's `LedgerStore` protocol, kept current as it is extended."
  protocol/LedgerStore)

(defn ^{:stratum 0} read-entry
  "`{:ledger/entry entry-or-nil :ledger/revision n-or-nil}` for key `k`."
  [store k]
  (protocol/read-entry store k))

(defn ^{:stratum 0} write-entry!
  "Store `entry` under `k` when `revision` is still the key's revision.
   Returns `{:ledger/revision n}`, the revision the write created."
  [store k revision entry]
  (protocol/write-entry! store k revision entry))

(defn ^{:stratum 0} entries
  "Every key with an entry: `[{:ledger/key :ledger/entry :ledger/revision}]`."
  [store]
  (protocol/entries store))

;; `extend` and `extend-protocol` give the protocol var a new value naming the
;; new implementation. This var takes each new value too, or `satisfies?`
;; through it would miss a type extended after this namespace loaded.
(add-watch #'protocol/LedgerStore ::follow
           (fn [_ _ _ current] (alter-var-root #'LedgerStore (constantly current))))
