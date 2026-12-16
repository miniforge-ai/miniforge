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
  "One durable authority ledger shared by gateways on the same pinned backend."
  (:require
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} open [owner]
  (let [shared (ledger/file-ledger (grant/model-control-directory owner))]
    (reify store/LedgerStore
      (read-entry [_ key]
        (grant/with-model-controls! owner #(store/read-entry shared key)))
      (write-entry! [_ key revision entry]
        (grant/with-model-controls! owner #(store/write-entry! shared key revision entry)))
      (entries [_]
        (grant/with-model-controls! owner #(store/entries shared))))))

(comment ::shared-model-authority)
