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
(ns ai.miniforge.sandbox-admission.core
  "Standalone intent registration. No provision grant or workflow authority."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} record-create! [db context request]
  (let [k (intent/key-for context request)]
    (anomaly/let-ok [stored (registry/confirmed-read! db k)
                     record (if (= store/absent stored)
                              (registry/insert! db k context request)
                              (:ledger/entry stored))]
      (registry/existing context request record))))
