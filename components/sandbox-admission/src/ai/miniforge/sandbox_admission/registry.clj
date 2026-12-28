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
(ns ai.miniforge.sandbox-admission.registry
  "A lost write reply cannot cause another operation or authorize dispatch."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-admission.access :as access]
   [ai.miniforge.sandbox-admission.intent :as intent]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refusal
  (let [translate (messages/create-translator "config/sandbox-admission/messages/system.edn" :sandbox-admission/messages)]
    (fn [type code] (anomaly/anomaly type (translate code) {}))))

(defn ^{:stratum 0} confirmed-read! [db k]
  ;; Reopening after a crash can reveal a rename that was never synced.
  (anomaly/let-ok [row (store/read-entry db k)]
    (if (= store/absent row) row (store/confirm-entry! db k row))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} existing! [db k context request {:ledger/keys [entry] :as row}]
  (if (and (= 1 (:ledger/revision row)) (not (anomaly/anomaly? row))
           (access/readable? context entry) (= k (intent/key-for context (:request entry))))
    (cond
      (not= row (store/confirm-entry! db k row)) (refusal :unavailable :unavailable)
      (= request (:request entry)) (select-keys entry [:operation-id])
      :else (refusal :conflict :conflict))
    ;; Report temporary store outages without exposing diagnostics or damaged records.
    (anomaly/let-ok [_ (store/store-identity! db false)]
      (if (and (anomaly/anomaly? row) (#{:unavailable :timeout} (:anomaly/type row))
               (not= :decode (get-in row [:anomaly/data :ledger/operation])))
        (refusal :unavailable :unavailable)
        (refusal :not-found :refused)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record-create! [db context request]
  (let [k (intent/key-for context request) stored (store/read-entry db k)
        record (when (= store/absent stored) (intent/queued context request))]
    (cond
      (nil? record) (existing! db k context request stored)
      (not (access/creatable? context record)) (refusal :not-found :refused)
      :else (let [result (store/write-entry! db k nil record)]
              (cond
                (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype result))
                (existing! db k context request (store/read-entry db k))
                (= {:ledger/revision 1} result) (select-keys record [:operation-id])
                :else (refusal :unavailable :unavailable))))))
