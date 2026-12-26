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
(ns ai.miniforge.ledger-store.pinned
  "Guard every access to a durable lease ledger with its original generation."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.ledger-store.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} PinIdentity
  (pin-of [ledger]))

(defn- ^{:stratum 0} unavailable []
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable {}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} guarded [ledger expected checked]
  (reify PinIdentity
    (pin-of [_] expected)
    store/LedgerStore
    (read-entry [_ key] (checked #(store/read-entry ledger key)))
    (write-entry! [_ key revision entry] (checked #(store/write-entry! ledger key revision entry)))
    (entries [_] (checked #(store/entries ledger)))
    store/DurableLedger
    (durable? [_] (and (satisfies? store/DurableLedger ledger) (store/durable? ledger)))
    store/PinnedStore
    (store-identity! [_ _] (checked (constantly expected)))
    (probe-pinned! [_] (checked #(store/probe-pinned! ledger)))))

(defn- ^{:stratum 1} with-confirmation [base ledger checked]
  (reify PinIdentity
    (pin-of [_] (pin-of base))
    store/LedgerStore
    (read-entry [_ key] (store/read-entry base key))
    (write-entry! [_ key revision entry] (store/write-entry! base key revision entry))
    (entries [_] (store/entries base))
    store/DurableLedger
    (durable? [_] (store/durable? base))
    store/PinnedStore
    (store-identity! [_ create?] (store/store-identity! base create?))
    (probe-pinned! [_] (store/probe-pinned! base))
    store/ConfirmEntry
    (confirm-entry! [_ key row] (checked #(store/confirm-entry! ledger key row)))))

(defn- ^{:stratum 1} with-replacement [base ledger checked]
  (reify PinIdentity
    (pin-of [_] (pin-of base))
    store/LedgerStore
    (read-entry [_ key] (store/read-entry base key))
    (write-entry! [_ key revision entry] (store/write-entry! base key revision entry))
    (entries [_] (store/entries base))
    store/DurableLedger
    (durable? [_] (store/durable? base))
    store/PinnedStore
    (store-identity! [_ create?] (store/store-identity! base create?))
    (probe-pinned! [_] (store/probe-pinned! base))
    store/ConfirmEntry
    (confirm-entry! [_ key row] (store/confirm-entry! base key row))
    store/ReplaceEntry
    (replace-entry! [_ key row entry] (checked #(store/replace-entry! ledger key row entry)))))

(defn- ^{:stratum 1} checked! [ledger expected operation]
  (if (= expected (store/store-identity! ledger false))
    (let [result (operation)]
      (if (= expected (store/store-identity! ledger false)) result (unavailable)))
    (unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create [ledger expected]
  (if (and (map? expected) (not (anomaly/anomaly? expected)) (satisfies? store/PinnedStore ledger))
    (anomaly/let-ok [_ (checked! ledger expected (constantly true))]
      (if (satisfies? PinIdentity ledger)
        (if (= expected (pin-of ledger)) ledger (unavailable))
        (let [checked (partial checked! ledger expected)
              base (guarded ledger expected checked)]
          (if (satisfies? store/ConfirmEntry ledger)
            (let [confirmed (with-confirmation base ledger checked)]
              (if (satisfies? store/ReplaceEntry ledger)
                (with-replacement confirmed ledger checked)
                confirmed))
            base))))
    (unavailable)))
