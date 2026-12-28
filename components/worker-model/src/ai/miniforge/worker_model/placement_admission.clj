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
(ns ai.miniforge.worker-model.placement-admission
  "Admission fence shared by hosted worker and model operations."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prefix :worker-model/placement)

(defn ^{:stratum 0} credential-admitted? [{:keys [placement-admissible?]} identity]
  (if-let [id (:credential/placement-id identity)]
    (placement-admissible? id (:model/binding identity))
    true))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} lock-id [id]
  (effect/attempt-id [prefix id] 0))

(defn ^{:stratum 1} worker-admissible?
  "Read the exact attachment and stop decision; an uncertain outcome cannot admit work."
  [{:keys [authority-ledger]} id binding]
  (anomaly/let-ok [attached (ledger/read-entry authority-ledger [prefix id :lease])
                   closing (ledger/read-entry authority-ledger [prefix id :closing])
                   outcome (ledger/read-entry authority-ledger [prefix id :outcome])]
    (and (:ledger/entry attached) (= binding (get-in attached [:ledger/entry :placement/binding]))
         (nil? (:ledger/entry closing))
         (or (= ledger/absent outcome)
             (contains? #{:completed :failed} (get-in outcome [:ledger/entry :placement/outcome]))))))

(comment (lock-id "fixture"))
