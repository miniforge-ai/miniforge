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
   [ai.miniforge.worker-model.control-ledger :as control]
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
   [:launch/binding worker/Binding] [:launch/profile schema/profile]
   [:launch/gateway-digest {:optional true} [:re #"[0-9a-f]{64}"]]])

(defn ^{:stratum 0} launch-key [binding]
  [:worker-model/launch (hash/content-hash binding)])

(defn- ^{:stratum 0} launch-entry [binding profile gateway-url]
  (cond-> {:launch/state :launch/admitted :launch/binding binding :launch/profile profile}
    gateway-url (assoc :launch/gateway-digest (hash/content-hash gateway-url))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} launch-matches?
  ([options binding profile] (launch-matches? options binding profile nil))
  ([{:keys [authority-ledger]} binding profile gateway-url]
   (anomaly/let-ok [{:ledger/keys [entry]} (ledger/read-entry authority-ledger (launch-key binding))]
     (and (m/validate Launch entry)
          (= binding (:launch/binding entry))
          (= (dissoc profile :model/policy-revision)
             (dissoc (:launch/profile entry) :model/policy-revision))
          (or (nil? gateway-url) (= (hash/content-hash gateway-url) (:launch/gateway-digest entry)))))))

(defn ^{:stratum 1} launch-recorded?
  "An acknowledged launch record exists, or an anomaly if its presence is uncertain."
  [{:keys [authority-ledger]} binding]
  (anomaly/let-ok [stored (ledger/read-entry authority-ledger (launch-key binding))]
    (boolean (:ledger/revision stored))))

(defn ^{:stratum 1} record-launch!
  "Retain a trusted launch reservation once. The hosted runner also retains
   its gateway identity so a recovered controller cannot redirect a bearer."
  ([options binding profile] (record-launch! options binding profile nil))
  ([{:keys [authority-ledger]} binding profile gateway-url]
   (let [entry (launch-entry binding profile gateway-url)]
     (if (m/validate Launch entry)
       (ledger/write-entry! authority-ledger (launch-key binding) nil entry)
       (credential/denied)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reconcile-launch!
  "Confirm an exact interrupted launch publication, without creating one
   that was never reserved."
  [{:keys [authority-ledger] :as options} binding profile gateway-url]
  (let [key (launch-key binding)
        stored (ledger/read-entry authority-ledger key)
        entry (launch-entry binding profile gateway-url)]
    (if (and (anomaly/anomaly? stored) (m/validate Launch entry))
      (if (:ledger/revision (control/resume-pending! authority-ledger key entry))
        true
        stored)
      (launch-matches? options binding profile gateway-url))))

(defn ^{:stratum 2} current [options token]
  (anomaly/let-ok [identity (credential/identify options token)]
    (when identity
      (anomaly/let-ok [allowed? (session-grant options identity)
                       launched? (launch-matches? options (:model/binding identity) (:model/profile identity))]
        (when (and allowed? launched?) (credential/identify options token))))))

(defn ^{:stratum 2} issue!
  ([options acting binding profile] (issue! options acting binding profile (constantly true)))
  ([options acting binding profile reserve!]
   (anomaly/let-ok [launched? (launch-matches? options binding profile)
                    allowed? (when launched? (session-grant options {:model/binding binding}))]
     (if allowed?
       (credential/issue! options acting binding profile reserve!)
       (credential/denied)))))

(defn ^{:stratum 2} renew! [options placement-id acting binding profile digest retained?]
  (credential/renew! options digest (:worker/grant-id binding)
                     (fn [entry]
                       (when (= [placement-id acting binding profile]
                                ((juxt :credential/placement-id :model/acting :model/binding :model/profile) entry))
                         (anomaly/let-ok [retained (retained? digest)
                                          launched (when retained (launch-matches? options binding profile))]
                           (when launched (session-grant options entry)))))))

(comment ::current-workload)
