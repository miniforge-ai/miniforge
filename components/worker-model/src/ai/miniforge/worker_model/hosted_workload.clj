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
(ns ai.miniforge.worker-model.hosted-workload
  "The live worker-session grant and the credential bound to it."
  (:require
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.schema :as schema]
   [ai.miniforge.worker-model.workload-credential :as credential]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} session-grant [{:keys [clock current-grant!]} {:model/keys [binding]}]
  (let [id (:worker/grant-id binding)
        scope (select-keys binding [:worker/tenant-id :worker/run-id :worker/task-id])]
    (anomaly/let-ok [record (current-grant! id)
                     signed? (grant/check-signature record)]
      (when (and (= id (:grant/id record))
                 (= :effect/spend (:grant/effect-class record))
                 (= (str (:worker/principal-id binding)) (:grant/principal record))
                 signed?
                 (not-any? #(contains? (:grant/constraints record) %) [:constraint/max-cost-usd :constraint/max-tokens])
                 (grant/authorized? (grant/authorize record {:effect/scope scope :usage/count 1} (clock))))
        record))))

(def ^{:stratum 0} Launch
  [:map {:closed true} [:launch/state [:= :launch/admitted]]
   [:launch/binding worker/Binding] [:launch/profile schema/profile]])

(defn ^{:stratum 0} launch-key [binding]
  [:worker-model/launch (hash/content-hash binding)])

(defn- ^{:stratum 0} placement-key [binding]
  [:worker-model/placement (hash/content-hash binding)])

(defn ^{:stratum 0} pending-placements [{:keys [authority-ledger]}]
  (anomaly/let-ok [rows (ledger/entries authority-ledger)]
    (into [] (comp (filter #(= :worker-model/placement (first (:ledger/key %))))
                   (map :ledger/entry)
                   (filter #(= :pending (:placement/state %)))) rows)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch-matches? [{:keys [authority-ledger]} binding profile]
  (anomaly/let-ok [{:ledger/keys [entry]} (ledger/read-entry authority-ledger (launch-key binding))]
    (and (m/validate Launch entry)
         (= binding (:launch/binding entry))
         (= (dissoc profile :model/policy-revision)
            (dissoc (:launch/profile entry) :model/policy-revision)))))

(defn ^{:stratum 1} record-launch!
  "Retain a trusted launch reservation once. Withdraw access through the
   bearer or worker grant revocation ports."
  [{:keys [authority-ledger]} binding profile]
  (let [entry {:launch/state :launch/admitted :launch/binding binding :launch/profile profile}]
    (if (m/validate Launch entry)
      (ledger/write-entry! authority-ledger (launch-key binding) nil entry)
      (credential/denied))))

(defn ^{:stratum 1} record-placement! [{:keys [authority-ledger] :as options} acting binding credential-id]
  (anomaly/let-ok [record (credential/read-by-id options credential-id)]
    (if (= {:model/acting acting :model/binding binding}
           (select-keys record [:model/acting :model/binding]))
      (ledger/write-entry! authority-ledger (placement-key binding) nil
                           {:placement/acting acting :placement/binding binding
                            :placement/lease (credential/lease-for binding)
                            :placement/credential-id credential-id :placement/state :pending})
      (credential/denied))))

(defn ^{:stratum 1} finish-placement! [{:keys [authority-ledger]} binding credential-id]
  (let [key (placement-key binding)]
    (anomaly/let-ok [{:ledger/keys [entry revision]} (ledger/read-entry authority-ledger key)]
      (when (and (string? credential-id) (= credential-id (:placement/credential-id entry)))
        (if (= :settled (:placement/state entry))
          true
          (ledger/write-entry! authority-ledger key revision (assoc entry :placement/state :settled)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} current [options token]
  (anomaly/let-ok [identity (credential/identify options token)]
    (when identity
      (anomaly/let-ok [allowed? (session-grant options identity)
                       launched? (launch-matches? options (:model/binding identity) (:model/profile identity))]
        (when (and allowed? launched?) (credential/identify options token))))))

(defn ^{:stratum 2} issue! [options acting binding profile]
  (anomaly/let-ok [launched? (launch-matches? options binding profile)
                   allowed? (when launched? (session-grant options {:model/binding binding}))]
    (if allowed?
      (credential/issue! options acting binding profile)
      (credential/denied))))

(comment ::current-workload)
