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
(ns ai.miniforge.sandbox-admission.withdrawal-record
  "Confirm the protected withdrawal record and replace only an exact prior revision."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.intent :as intent]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} valid? [evidence? {:keys [address withdrawal] :as report}]
  (let [{:keys [prior trigger execution preview]} withdrawal
        unconfirmed? (= :unconfirmed execution)]
    (and (evidence? report)
         (= (:tenant address) (get-in prior [:target :lease :lease/tenant-id]))
         (.isBefore ^java.time.Instant (:issued prior) (:expires prior))
         (= unconfirmed? (= :unconfirmed preview))
         (or (not= :invalid trigger) unconfirmed?))))

(defn- ^{:stratum 0} signature? [signature]
  (and (intent/plain? signature) (not (anomaly/anomaly? signature))
       (= #{:signature/key-id :signature/value} (set (keys signature)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} confirm! [{:keys [db key custody expected]} evidence? address {:ledger/keys [revision entry] :as row}]
  (let [{:keys [report signature]} entry]
    (when (and (#{1 2} revision) (signature? signature) (= #{:report :signature} (set (keys entry)))
               (= address (:address report)) (valid? evidence? report)
               (signing/signed? custody [expected key revision report] signature)
               (= row (store/confirm-entry! db key row)))
      (if (= 1 revision) :pending :recorded))))

(defn ^{:stratum 1} write! [{:keys [db key custody expected]} row report revision result]
  (let [signature (signing/sign custody [expected key revision report])
        entry {:report report :signature signature}
        written {:ledger/revision revision :ledger/entry entry}]
    (when (and (signature? signature)
               (signing/signed? custody [expected key revision report] signature)
               (= {:ledger/revision revision}
                  (if (= 1 revision)
                    (store/write-entry! db key nil entry)
                    (store/replace-entry! db key row entry)))
               (= written (store/confirm-entry! db key written)))
      result)))

(comment (valid? (constantly false) {}))
