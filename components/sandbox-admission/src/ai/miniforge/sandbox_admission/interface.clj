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
(ns ai.miniforge.sandbox-admission.interface
  "Standalone intent registration. No provision grant or workflow authority."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.registry :as registry]
   [ai.miniforge.sandbox-admission.reservation :as reservation]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid? (m/validator [:tuple intent/Context intent/Request]))

(defn ^{:stratum 0} reserve!
  "Trusted accounting only. Supply the immutable root budget and one exact, authenticated
   child allocation. Retry conflicts with identical inputs. No result authorizes dispatch."
  [db basis request]
  (reservation/change! db basis request false))

(defn ^{:stratum 0} settle!
  "Release concurrency only after independent confirmation of termination. Do not settle
   uncertain outcomes. The original count and spend remain charged."
  [db basis request]
  (reservation/change! db basis request true))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record-create!
  "Persist one standalone human create intent in a durable store with exact row confirmation.
   The service supplies the authenticated operator, session, current checker
   and assignments. Resolve project, definition and dataset IDs from the
   trusted plan, never from the wire. Replays require current read access.
   The operation reference grants no dispatch or delegated authority."
  [db context request]
  (if (and (ledger/durable? db) (satisfies? store/ConfirmEntry db) (valid? [context request])
           (= :human (get-in context [:principal :principal/kind])))
    (let [k (intent/key-for context request)]
      (anomaly/let-ok [stored (registry/confirmed-read! db k)
                       record (if (= store/absent stored)
                                (registry/insert! db k context request)
                                (:ledger/entry stored))]
        (registry/existing context request record)))
    (registry/refusal :invalid-input :invalid)))
