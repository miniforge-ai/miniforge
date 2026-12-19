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
(ns ai.miniforge.job-runner-environment.cancellation-receipt
  "Durable immutable target and correlated cancellation proof."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-runner-environment.cancellation-binding :as binding]
   [ai.miniforge.ledger-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cancellation-key [{:control/keys [scope run-id id]}]
  (into [:hosted-cancellation] (concat scope [run-id id])))

(defn- ^{:stratum 0} proof-for [{:control/keys [run-id attempt id intent-hash] :as identity} target receipt-id]
  {:proof/receipt-id receipt-id :proof/run-id run-id :proof/control-id id
   :proof/attempt attempt :proof/intent-hash intent-hash
   :proof/sha256 (hash/content-hash [:hosted-cancellation/v1 identity target receipt-id :cleanup/verified])})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-record [receipt-store identity]
  (let [key (cancellation-key identity)]
    (anomaly/let-ok [{:ledger/keys [entry revision] :as row} (store/read-entry receipt-store key)]
      (cond
        (and (nil? revision) (nil? entry)) row
        (or (nil? revision) (nil? entry)) (binding/unavailable)
        (not= identity (:cancel/identity entry)) (binding/stale)
        :else (store/confirm-entry! receipt-store key row)))))

(defn ^{:stratum 1} confirmed-receipt [identity {:cancel/keys [proof target receipt-id]}]
  (when proof
    (if (= proof (proof-for identity target receipt-id)) proof (binding/unavailable))))

(defn ^{:stratum 1} publish! [receipt-store identity target {:ledger/keys [entry revision]}]
  (let [proof (proof-for identity target (:cancel/receipt-id entry))]
    (anomaly/let-ok [_ (store/write-entry! receipt-store (cancellation-key identity) revision (assoc entry :cancel/proof proof))]
      proof)))

(defn- ^{:stratum 1} retain-new! [receipt-store identity target revision]
  (let [entry {:cancel/identity identity :cancel/target target :cancel/receipt-id (random-uuid)}]
    (anomaly/let-ok [saved (store/write-entry! receipt-store (cancellation-key identity) revision entry)]
      (assoc saved :ledger/entry entry))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retain! [receipt-store identity target]
  (anomaly/let-ok [{:ledger/keys [entry revision] :as row} (read-record receipt-store identity)]
    (cond
      (= target (:cancel/target entry)) row
      entry (binding/stale)
      :else (retain-new! receipt-store identity target revision))))

(defn ^{:stratum 2} read-proof [receipt-store settled? fenced-target! supervised-outcome-fencing? binding]
  (if-let [identity (binding/identity-for binding)]
    (anomaly/let-ok [{:ledger/keys [entry revision] :as original} (read-record receipt-store identity)
                     proof (confirmed-receipt identity entry)
                     row (if (and (nil? entry) fenced-target!)
                           (anomaly/let-ok [target (fenced-target! identity)]
                             (if target (retain-new! receipt-store identity target revision) original))
                           original)]
      (or proof
          (if-let [target (get-in row [:ledger/entry :cancel/target])]
            (anomaly/let-ok [settled (settled? identity target)]
              (when (true? settled) (publish! receipt-store identity target row)))
            (when (and (nil? entry) (true? supervised-outcome-fencing?)) (binding/not-dispatched)))))
    (binding/stale)))

(comment (read-proof nil (constantly false) nil false {}))
