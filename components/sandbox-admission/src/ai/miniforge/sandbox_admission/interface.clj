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
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.account :as account]
   [ai.miniforge.sandbox-admission.core :as core]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.registry :as registry]
   [ai.miniforge.sandbox-admission.reservation :as reservation]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid? (m/validator [:tuple intent/Context intent/Request]))

(defn- ^{:stratum 0} supported? [db]
  (and (satisfies? store/LedgerStore db) (ledger/durable? db) (satisfies? store/ConfirmEntry db)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} change-reservation! [db basis request finish?]
  (if (and (supported? db) (account/valid? [basis request])
           (account/matches-pool? basis request) (not= (:grant request) (:root basis)))
    (reservation/change! db basis request finish?)
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} record-create!
  "Persist one standalone human create intent in a durable store with exact row confirmation.
   The service supplies the authenticated operator, session, current checker
   and assignments. For creation, supply authoritative project, definition
   and dataset objects in :targets, including creators where present. Resolve
   them from the trusted plan. Replays require current operation read access.
   The operation reference grants no dispatch or delegated authority."
  [db context request]
  (if (and (supported? db) (valid? [context request])
           (= :human (get-in context [:principal :principal/kind])))
    (core/record-create! db context request)
    (registry/refusal :invalid-input :invalid)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reserve!
  "Trusted accounting only. Supply the immutable root budget and one exact, authenticated
   child allocation. Retry conflicts with identical inputs. No result authorizes dispatch."
  [db basis request]
  (change-reservation! db basis request false))

(defn ^{:stratum 2} settle!
  "Release concurrency only after independent confirmation of termination. Do not settle
   uncertain outcomes. The original count and spend remain charged."
  [db basis request]
  (change-reservation! db basis request true))

(comment
  (record-create! nil {} {}))
