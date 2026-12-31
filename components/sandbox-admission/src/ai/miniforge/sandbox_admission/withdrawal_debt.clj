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
(ns ai.miniforge.sandbox-admission.withdrawal-debt
  "Retain the exact stop report and acknowledge its independent audit publication."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.intent :as intent]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} valid? [evidence? {:keys [address withdrawal] :as report}]
  (let [{:keys [prior trigger execution preview]} withdrawal
        unconfirmed? (= :unconfirmed execution)]
    (and (evidence? report)
         (= (:tenant address) (get-in prior [:target :lease :lease/tenant-id]))
         (.isBefore ^java.time.Instant (:issued prior) (:expires prior))
         (= unconfirmed? (= :unconfirmed preview))
         (or (not= :invalid trigger) unconfirmed?))))

(defn- ^{:stratum 0} failure [error]
  (let [fatal (cleanup/fatal-cause error)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread))))
  :unknown)

(defn- ^{:stratum 0} acknowledged? [publish! report evidence?]
  (let [reply (publish! report)]
    (and (intent/plain? reply) (evidence? (:confirmed reply)) (= {:confirmed report} reply))))

(defn- ^{:stratum 0} signature? [signature]
  (and (intent/plain? signature) (not (anomaly/anomaly? signature))
       (= #{:signature/key-id :signature/value} (set (keys signature)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} guarded! [ports address valid-input? act!]
  (try
    (or (when (and (intent/plain? ports) (valid-input?))
          (let [{:keys [ledger expected custody]} ports
                db (ledger/pin-store ledger expected)
                key [:sandbox/withdrawal-v1 (:tenant address) (:operation address) (:event address)]]
            (when (and (= :file (:ledger/kind expected)) (ledger/durable? db)
                       (satisfies? store/ConfirmEntry db) (satisfies? store/ReplaceEntry db))
              (act! {:db db :key key :custody custody} (store/read-entry db key)))))
        :unknown)
    (catch Exception e (failure e))))

(defn- ^{:stratum 1} confirm! [{:keys [db key custody]} evidence? address {:ledger/keys [revision entry] :as row}]
  (let [{:keys [report signature]} entry]
    (when (and (#{1 2} revision) (signature? signature) (= #{:report :signature} (set (keys entry)))
               (= address (:address report)) (valid? evidence? report)
               (signing/signed? custody [key revision report] signature)
               (= row (store/confirm-entry! db key row)))
      (if (= 1 revision) :pending :recorded))))

(defn- ^{:stratum 1} write! [{:keys [db key custody]} row report revision result]
  (let [signature (signing/sign custody [key revision report])
        entry {:report report :signature signature}
        expected {:ledger/revision revision :ledger/entry entry}]
    (when (and (signature? signature)
               (signing/signed? custody [key revision report] signature)
               (= {:ledger/revision revision}
                  (if (= 1 revision)
                    (store/write-entry! db key nil entry)
                    (store/replace-entry! db key row entry)))
               (= expected (store/confirm-entry! db key expected)))
      result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retain! [ports {:keys [evidence?]} {:keys [address] :as report}]
  (guarded! ports address #(valid? evidence? report)
            (fn [state row]
              (cond
                (= store/absent row) (write! state row report 1 :pending)
                (= report (get-in row [:ledger/entry :report])) (confirm! state evidence? address row)))))

(defn ^{:stratum 2} retry! [ports {:keys [address? evidence?]} address publish!]
  (guarded! ports address #(and (address? address) (fn? publish!))
            (fn [state row]
              (case (confirm! state evidence? address row)
                :recorded :recorded
                :pending (let [report (get-in row [:ledger/entry :report])]
                           (if (acknowledged? publish! report evidence?)
                             (write! state row report 2 :recorded)
                             :pending))
                :unknown))))

(comment (retry! {} {} {} nil))
