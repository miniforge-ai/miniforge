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
(ns ai.miniforge.worker-model.hosted
  "Compose credentials, live eligibility and durable model spend in the trusted service."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.worker-model.authority :as authority]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.hosted-context :as context]
   [ai.miniforge.worker-model.placement-admission :as admission]
   [ai.miniforge.worker-model.hosted-workload :as workload]
   [ai.miniforge.worker-model.hosted-intent :as intent]
   [ai.miniforge.worker-model.lease-authority :as lease-authority]
   [ai.miniforge.worker-model.readiness-settings :as readiness]
   [ai.miniforge.worker-model.schema :as schema]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Options
  [:map {:closed true}
   [:environment env/Controller]
   [:authority-ledger [:fn #(satisfies? ledger/LedgerStore %)]]
   [:authority-store :map]
   [:credential-ttl-seconds [:int {:min 1 :max 900}]]
   [:effect-directory schema/nonblank]
   [:current-grant! fn?]
   [:placement-admissible? fn?]
   [:clock fn?]
   [:generate! fn?]
   [:readiness-wait-ms {:optional true} readiness/WaitMs]])

(def ^{:stratum 0} ^:private scope-keys [:model/binding :model/profile :model/audience :model/input-sha256 :effect/id])

(defn ^{:stratum 0} prepare!
  [{:keys [clock] :as options} token gateway-profile input]
  (anomaly/let-ok [identity (workload/current options token)
                   admitted (when identity (admission/credential-admitted? options identity))]
    (let [{:model/keys [profile acting binding]} identity]
      (when (and admitted (= (dissoc gateway-profile :model/policy-revision)
                              (dissoc profile :model/policy-revision)))
        (let [scope (context/scope binding profile input)]
          (anomaly/let-ok [approved (context/approved options scope)
                           environment (when approved (lease-authority/environment-for options identity))
                           lease (when environment (credential/current-lease environment acting binding))]
            (when (and approved (binding/live? identity lease (clock)))
              (anomaly/let-ok [id (intent/prepare-approved! options token identity profile input (:effect/id scope) approved)]
                (when id {:model/effect-id id :model/profile profile})))))))))

(defn- ^{:stratum 0} permit!
  [{:keys [clock] :as options} token auth scope provision-id check-provision! backend placement-id current? invocation-expiry]
  (anomaly/let-ok [current (workload/current options token)
                   admitted (when (and current (= placement-id (:credential/placement-id current)))
                              (admission/credential-admitted? options current))]
    (let [expected (assoc (select-keys auth [:model/acting :model/binding :model/audience])
                          :model/profile (:model/profile scope))]
      (when (and admitted (= expected (select-keys current (keys expected))))
        ;; The placement, tenant and bearer locks order withdrawals and the spend claim.
        (anomaly/let-ok [session (workload/session-grant options current)
                         provision ((:current-grant! options) provision-id)
                         fresh (context/approved options scope)]
          (when (and session fresh (= auth (context/authenticated auth fresh)))
            (let [ceiling (first (sort [(:grant/expires-at session) (:credential/expires-at current)
                                       invocation-expiry]))]
              (anomaly/let-ok [deadline (when (pos? (compare ceiling (clock)))
                                           (check-provision! provision ceiling))]
                (when (and deadline (current?))
                  {:admission/expires-at deadline
                   :admission/backend backend
                   :admission/current? current?})))))))))

(defn ^{:stratum 0} write-controls!
  [{:keys [authority-store authority-ledger]} tenant revision entry]
  (grant/with-model-admission! authority-store [tenant]
    (fn [_] (ledger/write-entry! authority-ledger (context/policy-key tenant) revision entry))))

(defn- ^{:stratum 0} call-result [value]
  (if (anomaly/anomaly? value)
    value
    {:call/value value
     :call/steps [{:step/name :step/model-dispatch
                   :step/outcome (case (:effect/state value)
                                   :succeeded :outcome/applied
                                   :failed :outcome/failed
                                   :outcome/uncertain)}]}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lookup-scope [record id]
  (assoc (select-keys (:effect/proposal record) scope-keys) :effect/id id))

(defn ^{:stratum 1} admit!
  [{:keys [authority-store current-grant!] :as options} token auth proposal commit!]
  (let [{:model/keys [acting binding invocation-grant-id]} auth
        scope (select-keys proposal scope-keys)
        dispatch! (fn [placement-id provision-id check-provision! backend current?]
                    (let [permit (partial permit! options token auth scope provision-id check-provision! backend placement-id)
                          ids (cond-> [provision-id (:worker/grant-id binding) invocation-grant-id
                                       (:worker/tenant-id binding) (credential/bearer-lock-id token)]
                                placement-id (conj (admission/lock-id placement-id)))
                          guarded (fn [claim!]
                                    (grant/with-model-admission! authority-store ids
                                      (fn [locks-current?]
                                        (anomaly/let-ok [current (authority/resolve-grant current-grant!
                                                                                         (:acting/principal-id acting)
                                                                                         (:effect/id scope) invocation-grant-id)]
                                          (claim! current (partial permit #(and (current?) (locks-current?))
                                                                   (:grant/expires-at current)))))))]
                      (call-result (commit! guarded))))
        result (anomaly/let-ok [identity (workload/current options token)
                                admitted (when identity (admission/credential-admitted? options identity))
                                environment (when admitted (lease-authority/environment-for options identity))]
                 (if environment
                   (env/model-dispatch! environment acting (credential/lease-for binding) (:effect/id scope)
                                        (partial dispatch! (:credential/placement-id identity)))
                   (credential/denied)))]
    (if (= :anomalies.execution-grant/admission-busy (anomaly/subtype result))
      (binding/refused :unavailable :anomalies.worker-model/authority-unavailable)
      (credential/lease-result result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} authenticate!
  [{:keys [effect-directory] :as options} token id]
  (anomaly/let-ok [identity (workload/current options token)]
    (when identity
      (anomaly/let-ok [_ (lease-authority/environment-for options identity)
                       record (effect/read-record effect-directory id)]
        (let [scope (lookup-scope record id)]
          (when (and (= (:store/id (:authority-store options)) (:effect/owner-store-id record))
                     (= (select-keys identity [:model/audience :model/binding :model/profile])
                        (select-keys scope [:model/audience :model/binding :model/profile])))
            (anomaly/let-ok [approved (context/approved options scope)]
              (when approved (context/authenticated identity approved)))))))))

(comment ::hosted-model-authority)
