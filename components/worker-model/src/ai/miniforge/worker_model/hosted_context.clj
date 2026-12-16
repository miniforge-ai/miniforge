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
(ns ai.miniforge.worker-model.hosted-context
  "Trusted context evidence and live label policy for a model destination."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Approval
  [:map {:closed true}
   [:context/scope :map]
   [:context/labels [:set {:min 1} :keyword]]
   [:context/grant-id :uuid]])

(def ^{:stratum 0} Policy
  [:map {:closed true}
   [:policy/revision :string]
   [:policy/destinations [:map-of [:tuple :keyword :string] [:set :keyword]]]])

(defn ^{:stratum 0} scope
  "The exact provider-bound digest and authority the trusted host evaluates."
  [binding profile input]
  (let [intent {:model/binding binding :model/profile profile
                :model/audience :worker/codex-model :model/input-sha256 (hash/content-hash input)}]
    (assoc intent :effect/id (effect/attempt-id [:worker/codex-model (hash/content-hash intent)] 0))))

(defn ^{:stratum 0} approval-digest [approval]
  (hash/content-hash approval))

(defn- ^{:stratum 0} ledger-value [store key]
  (anomaly/let-ok [entry (ledger/read-entry store key)]
    (:ledger/entry entry)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authenticated [identity {:keys [approval envelope]}]
  (assoc (select-keys identity [:model/acting :model/audience :model/binding])
         :model/invocation-grant-id (:context/grant-id approval)
         :model/context-sha256 (approval-digest [approval (:envelope/id envelope)])))

(defn- ^{:stratum 1} eligible? [scope approval policy]
  (let [{:model/keys [destination id policy-revision]} (:model/profile scope)
        allowed (get-in policy [:policy/destinations [destination id]])]
    (and (m/validate Approval approval) (= scope (:context/scope approval))
         (m/validate Policy policy) (= policy-revision (:policy/revision policy))
         (every? #(contains? allowed %) (:context/labels approval)))))

(defn ^{:stratum 1} ledger-sources [store]
  {:context! (fn [scope] (ledger-value store [:worker-model/context (:effect/id scope)]))
   :policy! (fn [tenant] (ledger-value store [:worker-model/policy tenant]))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} approved
  "An approval only when the exact bytes and every label are still eligible.
   The runtime-signed envelope must name the digest of the whole approval."
  [{:keys [context! policy!]} scope]
  (anomaly/let-ok [{:keys [approval envelope]} (context! scope)
                   policy (policy! (get-in scope [:model/binding :worker/tenant-id]))]
    (when (and (eligible? scope approval policy)
               (uuid? (:envelope/id envelope))
               (= :allow (:envelope/decision envelope))
               (= (approval-digest approval) (:envelope/model-approval-sha256 envelope))
               (effect/envelope-signed? envelope))
      {:approval approval :envelope envelope})))

(comment ::hosted-context-policy)
