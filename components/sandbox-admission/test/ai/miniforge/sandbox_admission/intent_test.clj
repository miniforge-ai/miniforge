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
(ns ai.miniforge.sandbox-admission.intent-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.fixtures :refer [context request snapshot with-journal]]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} create-requires-authority-and-survives-restart
  (with-journal
    (fn [open]
      (let [reader (assoc context :snapshot (snapshot ["status"]))
            record #(admission/record-create! (open) % request)]
        (is (anomaly/anomaly? (record reader)))
        (is (empty? (store/entries (open))))
        (let [result (record context)]
          (is (uuid? (:operation-id result)))
          (is (= result (record reader)))
          (is (= [1] (mapv :ledger/revision (store/entries (open))))))))))
