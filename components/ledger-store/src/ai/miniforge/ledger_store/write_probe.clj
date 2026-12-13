;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.ledger-store.write-probe
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} check! [store key]
  (anomaly/let-ok [before (ledger/read-entry store key)
                   after (ledger/write-entry! store key (:ledger/revision before) {})]
    (let [previous (:ledger/revision before)
          written (:ledger/revision after)]
      (and (integer? written) (or (nil? previous) (> written previous))))))

(comment
  (check! nil []))
