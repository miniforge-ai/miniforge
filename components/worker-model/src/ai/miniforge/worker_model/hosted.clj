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
   [:credential-ttl-seconds [:int {:min 1 :max 900}]]
   [:effect-directory schema/nonblank]
   [:grant-directory schema/nonblank]
   [:clock fn?]
   [:context! fn?]
   [:policy! fn?]
   [:generate! fn?]])

(def ^{:stratum 0} ^:private scope-keys [:model/binding :model/profile :model/audience :model/input-sha256 :effect/id])

(defn ^{:stratum 0} prepare!
  [{:keys [environment clock] :as options} token profile input]
  (anomaly/let-ok [identity (workload/current options token)]
    (when (= profile (:model/profile identity))
      (anomaly/let-ok [lease (credential/current-lease environment (:model/acting identity) (:model/binding identity))]
        (when (binding/live? identity lease (clock))
          (let [scope (context/scope (:model/binding identity) profile input)]
            (anomaly/let-ok [approved (context/approved options scope)]
              (when approved
                (intent/prepare-approved! options token identity profile input (:effect/id scope) approved)))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lookup-scope [record id]
  (assoc (select-keys (:effect/proposal record) scope-keys) :effect/id id))

(defn ^{:stratum 1} authorize! [options proposal input]
  (let [scope (context/scope (:model/binding proposal) (:model/profile proposal) input)]
    (when (= scope (select-keys proposal scope-keys))
      (when-let [{:keys [approval envelope]} (context/approved options scope)]
        (and (= (:model/invocation-grant-id proposal) (:context/grant-id approval))
             (= (:model/context-sha256 proposal) (context/approval-digest [approval (:envelope/id envelope)])))))))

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
