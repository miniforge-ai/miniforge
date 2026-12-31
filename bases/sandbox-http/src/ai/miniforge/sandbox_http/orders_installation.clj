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
(ns ai.miniforge.sandbox-http.orders-installation
  "API surface class 1. Bind the first private orders pin to its service ledger."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-http.orders-credential :as credential]
   [ai.miniforge.sandbox-http.response :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} allocation [{:keys [tenant environment]}]
  [:sandbox/orders-installation-v1 tenant environment])

(defn- ^{:stratum 0} pinned [{:keys [ledger expected custody]} scope]
  (when (and (response/plain? scope) (not (.isInterrupted (Thread/currentThread)))
             (satisfies? protocol/KeyCustody custody) (response/plain? expected) (= :file (:ledger/kind expected))
             (satisfies? store/ConfirmEntry ledger) (ledger/durable? ledger))
    (let [db (ledger/pin-store ledger expected)]
      (when (and (satisfies? store/ConfirmEntry db) (ledger/durable? db)) db))))

(defn- ^{:stratum 0} confirm! [db {:keys [expected custody]} scope key]
  (let [{:ledger/keys [entry revision] :as row} (store/read-entry db key)
        {:keys [pin signature]} entry]
    (when (and (= 1 revision) (response/plain? pin) (response/plain? entry)
               (= entry {:scope scope :pin pin :signature signature})
               (signing/signed? custody [expected key 1 scope pin] signature)
               (= row (store/confirm-entry! db key row)))
      pin)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} lookup!
  "Reopen the original allocation under the service fence. Verify the file
   against the returned private record before each handoff."
  [installation scope]
  (when-let [db (pinned installation scope)]
    (confirm! db installation scope (allocation scope))))

(defn ^{:stratum 1} enroll!
  "Before dispatch, under the service fence, supply the approved allocation
   scope, protected private directory and pinned service store. On a lost
   reply reconcile through lookup!. Never replace a prior allocation."
  [{:keys [custody expected] :as installation} credentials scope]
  (when-let [db (pinned installation scope)]
    (let [key (allocation scope)]
      (when (= store/absent (store/read-entry db key))
        (when-let [pin (credential/issue! credentials scope)]
          (let [signature (signing/sign custody [expected key 1 scope pin])
                entry {:pin pin :scope scope :signature signature}]
            (when (and (response/plain? signature) (not (anomaly/anomaly? signature))
                       (signing/signed? custody [expected key 1 scope pin] signature)
                       (= {:ledger/revision 1} (store/write-entry! db key nil entry))
                       (= pin (confirm! db installation scope key)))
              pin)))))))

(comment (allocation {}))
