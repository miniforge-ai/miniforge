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
(ns ai.miniforge.ledger-store.refusal
  "The store's refusals as anomalies: each reason's anomaly type and its
   system message. The reasons keep the keywords they had in
   agent-environment, so callers that match on them see no change."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate a ledger-store system message."
  (messages/create-translator "config/ledger-store/messages/system.edn" :ledger-store/messages))

(def ^{:stratum 0} reason->type
  "Anomaly type of each reason, as agent-environment gives it; any other is a fault."
  {:anomalies.agent-environment/invalid-input :invalid-input
   :anomalies.agent-environment/ledger-export-invalid :invalid-input
   :anomalies.agent-environment/ledger-conflict :conflict
   :anomalies.agent-environment/ledger-restore-conflict :conflict
   :anomalies.agent-environment/ledger-unavailable :unavailable})

(def ^{:stratum 0} ledger-reasons
  "The only reasons a ledger failure carries; any other is unavailability."
  #{:anomalies.agent-environment/ledger-conflict :anomalies.agent-environment/ledger-unavailable})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reason-anomaly
  [reason data]
  (anomaly/sub-anomaly (get reason->type reason :fault) reason (t reason) data))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} store-failure
  "A store anomaly carrying a ledger reason, unchanged; any other becomes
   the ledger being unavailable, with the store's anomaly kept as data."
  [result k]
  (if (contains? ledger-reasons (anomaly/subtype result))
    result
    (reason-anomaly :anomalies.agent-environment/ledger-unavailable
                    {:ledger/key k :ledger/store-anomaly result})))
