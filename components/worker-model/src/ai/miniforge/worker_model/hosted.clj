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
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.hosted-context :as context]
   [ai.miniforge.worker-model.hosted-workload :as workload]
   [ai.miniforge.worker-model.hosted-intent :as intent]
   [ai.miniforge.worker-model.schema :as schema]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Options
  [:map {:closed true}
   [:environment env/Controller]
   [:credentials [:fn #(satisfies? ledger/LedgerStore %)]]
   [:controls [:fn #(satisfies? ledger/LedgerStore %)]]
   [:credential-ttl-seconds [:int {:min 1 :max 900}]]
   [:effect-directory schema/nonblank]
   [:grant-directory schema/nonblank]
   [:clock fn?]
   [:generate! fn?]])

(def ^{:stratum 0} ^:private scope-keys [:model/binding :model/profile :model/audience :model/input-sha256 :effect/id])

(defn ^{:stratum 0} prepare!
  [{:keys [environment clock] :as options} token gateway-profile input]
  (anomaly/let-ok [identity (workload/current options token)]
    (let [{:model/keys [profile acting binding]} identity]
      (when (and identity (= (dissoc gateway-profile :model/policy-revision)
                              (dissoc profile :model/policy-revision)))
        (anomaly/let-ok [lease (credential/current-lease environment acting binding)]
          (when (binding/live? identity lease (clock))
            (let [scope (context/scope binding profile input)]
              (anomaly/let-ok [approved (context/approved options scope)]
                (when approved
                  (anomaly/let-ok [id (intent/prepare-approved! options token identity profile input (:effect/id scope) approved)]
                    (when id {:model/effect-id id :model/profile profile})))))))))))

(defn- ^{:stratum 0} invoke-admitted! [options token auth scope commit!]
  (anomaly/let-ok [current (workload/current options token)]
    (if (= (select-keys current [:model/acting :model/binding :model/audience :model/profile])
           (assoc (select-keys auth [:model/acting :model/binding :model/audience])
                  :model/profile (:model/profile scope)))
      (let [admitted (context/admit! options scope auth)]
        (cond
          (= :conflict (:anomaly/type admitted))
          (binding/refused :unavailable :anomalies.worker-model/authority-unavailable)
          (anomaly/anomaly? admitted) admitted
          (true? admitted)
          (anomaly/let-ok [live (workload/current options token)]
            (if (= current live) (commit!) (credential/denied)))
          :else (credential/denied)))
      (credential/denied))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lookup-scope [record id]
  (assoc (select-keys (:effect/proposal record) scope-keys) :effect/id id))

(defn ^{:stratum 1} admit!
  [{:keys [environment] :as options} token auth proposal commit!]
  (let [{:model/keys [acting binding]} auth
        scope (select-keys proposal scope-keys)
        run! (partial invoke-admitted! options token auth scope commit!)
        result (env/model-dispatch! environment acting (credential/lease-for binding) run!)]
    (cond
      (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype result))
      (binding/refused :unavailable :anomalies.worker-model/authority-unavailable)
      (and (= :conflict (:anomaly/type result))
           (= "anomalies.agent-environment" (some-> result anomaly/subtype namespace)))
      (credential/denied)
      :else result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} authenticate!
  [{:keys [effect-directory] :as options} token id]
  (anomaly/let-ok [identity (workload/current options token)]
    (when identity
      (anomaly/let-ok [record (effect/read-record effect-directory id)]
        (let [scope (lookup-scope record id)]
          (when (= (select-keys identity [:model/audience :model/binding :model/profile])
                   (select-keys scope [:model/audience :model/binding :model/profile]))
            (anomaly/let-ok [approved (context/approved options scope)]
              (when approved (context/authenticated identity approved)))))))))

(comment ::hosted-model-authority)
