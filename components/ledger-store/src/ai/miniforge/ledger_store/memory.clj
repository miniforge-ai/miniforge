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
(ns ai.miniforge.ledger-store.memory
  "A ledger store in one atom: the compare-and-set and revision guarantees for
   one process's lifetime, so for tests and fakes, never a restartable controller."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [ai.miniforge.ledger-store.validation :as validation]
   [ai.miniforge.ledger-store.write-probe :as probe]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} written
  [stored k revision entry]
  (if (= revision (get-in stored [k :ledger/revision]))
    (assoc stored k {:ledger/entry entry :ledger/revision ((fnil inc 0) revision)})
    stored))

(defn- ^{:stratum 0} listed
  [[k stored]]
  (assoc stored :ledger/key k))

;------------------------------------------------------------------------------ Layer 1

(defrecord ^{:stratum 1} MemoryLedger [state]
  ledger/LedgerStore
  (read-entry [_ k]
    (get @state k ledger/absent))
  (write-entry! [_ k revision entry]
    (let [[before after] (swap-vals! state written k revision entry)]
      (if (= revision (get-in before [k :ledger/revision]))
        {:ledger/revision (get-in after [k :ledger/revision])}
        (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k}))))
  (entries [_]
    (mapv listed @state))
  ledger/ReplaceEntry
  (replace-entry! [_ k row entry]
    (let [expected (when (map? row) (into {} row))
          revision (:ledger/revision expected)
          matches? #(and (pos-int? revision) (validation/same-row? expected (get % k)))
          [before after] (swap-vals! state #(if (matches? %) (written % k revision entry) %))]
      (if (not (identical? before after))
        {:ledger/revision (get-in after [k :ledger/revision])}
        (refusal/reason-anomaly :anomalies.agent-environment/ledger-conflict {:ledger/key k}))))
  ledger/WriteProbe
  (probe-write! [this key] (probe/check! this key)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  []
  (->MemoryLedger (atom {})))
