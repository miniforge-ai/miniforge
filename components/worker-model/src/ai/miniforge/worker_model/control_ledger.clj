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
(ns ai.miniforge.worker-model.control-ledger
  "One durable authority ledger shared by gateways on the pinned backend.
   An update's durable fence keeps an unconfirmed replacement from becoming
   authority in another process."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.binding :as binding]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fence-key [key]
  (into [::publication] key))

(defn- ^{:stratum 0} unresolved []
  (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-acknowledged [shared key]
  (let [fence (fence-key key)]
    (anomaly/let-ok [before (store/read-entry shared fence)]
      (if (:ledger/entry before)
        (unresolved)
        (anomaly/let-ok [stored (store/read-entry shared key)
                         after (store/read-entry shared fence)]
          (if (= before after) stored (unresolved)))))))

(defn- ^{:stratum 1} publish! [shared key revision entry]
  (let [fence (fence-key key)]
    (anomaly/let-ok [before (store/read-entry shared fence)]
      (if (:ledger/entry before)
        (unresolved)
        (anomaly/let-ok [pending (store/write-entry! shared fence (:ledger/revision before) {:publication/pending? true})]
          (let [result (store/write-entry! shared key revision entry)]
            (if (get-in result [:anomaly/data :ledger/undo])
              result
              (anomaly/let-ok [_ (store/write-entry! shared fence (:ledger/revision pending) nil)]
                result))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open [owner]
  (let [shared (ledger/file-ledger (grant/model-control-directory owner))]
    (reify store/LedgerStore
      (read-entry [_ key]
        (grant/with-model-controls! owner #(read-acknowledged shared key)))
      (write-entry! [_ key revision entry]
        (grant/with-model-controls! owner #(publish! shared key revision entry)))
      (entries [_]
        (grant/with-model-controls! owner
          #(anomaly/let-ok [records (store/entries shared)]
             (let [keys (remove (fn [key] (= ::publication (first key))) (map :ledger/key records))
                   checked (mapv (fn [key] (anomaly/let-ok [row (read-acknowledged shared key)]
                                              (assoc row :ledger/key key))) keys)]
               (or (some (fn [row] (when (anomaly/anomaly? row) row)) checked) checked))))))))

(comment ::shared-model-authority)
