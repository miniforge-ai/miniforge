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
   [ai.miniforge.sandbox-admission.intent :as intent]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-admission/messages/system.edn" :sandbox-admission/messages))

(def ^{:private true :stratum 0} valid? (m/validator intent/Record))

(defn ^{:stratum 0} confirmed-read! [db k]
  ;; Reopening after a crash can reveal a rename that was never synced.
  (anomaly/let-ok [row (store/read-entry db k)]
    (if (= store/absent row) row (store/confirm-entry! db k row))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal [type code]
  (anomaly/anomaly type (translate code) {}))

(defn- ^{:stratum 1} intact? [{:keys [actor request digest] :as record}]
  (and (valid? record) (= digest (intent/fingerprint actor request))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} existing [context request record]
  (cond
    (not (intact? record)) (refusal :fault :unavailable)
    (not (access/readable? context record)) (refusal :not-found :refused)
    (not= request (:request record)) (refusal :conflict :conflict)
    :else (select-keys record [:operation-id])))

(defn ^{:stratum 2} insert! [db k context request]
  (let [record (intent/queued context request)]
    (if (and (valid? record) (access/creatable? context record))
      (let [written (store/write-entry! db k nil record)]
        (cond
          (not (anomaly/anomaly? written)) record
          (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype written))
          (anomaly/let-ok [found (confirmed-read! db k)] (:ledger/entry found))
          :else written))
      (refusal :not-found :refused))))
