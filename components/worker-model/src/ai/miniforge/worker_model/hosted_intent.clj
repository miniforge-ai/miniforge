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
(ns ai.miniforge.worker-model.hosted-intent
  "Retain the authorized model effect once under its exact scope."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.worker-model.authority :as authority]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.hosted-context :as context]
   [ai.miniforge.worker-model.hosted-workload :as workload]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} matching-proposal? [record proposal grant-id envelope-id]
  (and (:effect/signature record)
       (= [:effect/spend proposal grant-id envelope-id]
          ((juxt :effect/class :effect/proposal :effect/grant-id :effect/envelope-id) record))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} retain-effect! [{:keys [effect-directory clock authority-store]} id proposal
                                    {:keys [approval envelope]}]
  (let [grant-id (:context/grant-id approval)
        envelope-id (:envelope/id envelope)
        opts {:effect-id id :effect-class :effect/spend :grant-id grant-id :owner-store-id (:store/id authority-store)
              :envelope-id envelope-id :envelope envelope :proposal proposal}]
    (anomaly/let-ok [prior (effect/read-record effect-directory id)]
      (let [same? (= (context/invocation-scope proposal) (context/invocation-scope (:effect/proposal prior)))
            pending (when same? (binding/retained-effect-conflict prior))]
        (cond
          (and prior (not= (:store/id authority-store) (:effect/owner-store-id prior)))
          (binding/refused :unauthorized :anomalies.worker-model/model-refused)
          pending pending
          (matching-proposal? prior proposal grant-id envelope-id) id
          (or (nil? prior) (and same? (= :proposed (:effect/state prior))))
          (grant/with-model-owner! authority-store id true
            #(anomaly/let-ok [_ (effect/save-signed-proposal! effect-directory prior opts (clock))] id))
          :else (binding/refused :conflict :anomalies.worker-model/model-refused))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare-approved!
  [{:keys [clock grant-directory] :as options} token identity profile input id approved]
  (let [auth (context/authenticated identity approved)
        proposal (binding/proposal profile auth input)
        principal (get-in auth [:model/acting :acting/principal-id])
        grant-id (:model/invocation-grant-id auth)
        effect-scope (assoc proposal :effect/id id)]
    (anomaly/let-ok [current (authority/resolve-grant (partial grant/current grant-directory) principal id grant-id)
                     signed? (grant/check-signature current)
                     live (workload/current options token)]
      (when (and (= identity live)
                 (= :effect/spend (:grant/effect-class current)) signed?
                 (grant/authorized? (grant/authorize current {:effect/scope effect-scope :usage/count 1} (clock))))
        (retain-effect! options id proposal approved)))))

(comment ::hosted-model-effect)
