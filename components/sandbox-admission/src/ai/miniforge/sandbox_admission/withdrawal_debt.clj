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
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-admission.withdrawal-record :as record]
   [ai.miniforge.sandbox-admission.intent :as intent]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failure [error]
  (let [fatal (cleanup/fatal-cause error)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread))))
  :unknown)

(defn- ^{:stratum 0} remember! [report evidence? address state row]
  (cond
    (= store/absent row) (record/write! state row report 1 :pending)
    (= report (get-in row [:ledger/entry :report])) (record/confirm! state evidence? address row)))

(defn- ^{:stratum 0} publish-pending! [state row publish! evidence?]
  (let [report (get-in row [:ledger/entry :report])
        reply (publish! report)]
    (if (and (intent/plain? reply) (evidence? (:confirmed reply)) (= {:confirmed report} reply))
      (record/write! state row report 2 :recorded)
      :pending)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} guarded! [ports address valid-input? act!]
  (try
    (or (when (and (intent/plain? ports) (valid-input?))
          (let [{:keys [ledger expected custody]} ports
                db (ledger/pin-store ledger expected)
                key [:sandbox/withdrawal-v1 (:tenant address) (:operation address) (:event address)]]
            (when (and (= :file (:ledger/kind expected)) (ledger/durable? db)
                       (satisfies? store/ConfirmEntry db) (satisfies? store/ReplaceEntry db))
              (act! {:db db :key key :custody custody :expected expected} (store/read-entry db key)))))
        :unknown)
    (catch Exception e (failure e))))

(defn- ^{:stratum 1} resume! [address publish! evidence? state row]
  (case (record/confirm! state evidence? address row)
    :recorded :recorded
    :pending (publish-pending! state row publish! evidence?)
    :unknown))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retain! [ports {:keys [evidence?]} {:keys [address] :as report}]
  (guarded! ports address #(record/valid? evidence? report) (partial remember! report evidence? address)))

(defn ^{:stratum 2} retry! [ports {:keys [address? evidence?]} address publish!]
  (guarded! ports address #(and (address? address) (fn? publish!)) (partial resume! address publish! evidence?)))

(comment (retry! {} {} {} nil))
