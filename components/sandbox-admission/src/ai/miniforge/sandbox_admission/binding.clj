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
(ns ai.miniforge.sandbox-admission.binding
  "Confirm the original standalone acquisition for trusted data delivery."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.sandbox-admission.acquisition :as acquisition]
   [ai.miniforge.sandbox-admission.lookup :as lookup]
   [ai.miniforge.sandbox-admission.provision :as provision]
   [ai.miniforge.sandbox-admission.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} binding-for [record grant-id {:keys [target lease correlation]}]
  (let [{:keys [tenant principal session]} (:actor record)]
    {:grant-id grant-id :lease lease
     :ticket {:tenant tenant :environment (:lease/task-id lease) :generation (:lease/generation lease)
              :uid (:lease/environment-uid lease) :target target :run (:lease/run-id lease)
              :operation (:operation-id record) :attempt (:task-id record) :correlation correlation
              :principal principal :session session :intent-digest (:digest record)
              :plan-digest (get-in record [:request :plan-digest])}}))

(defn- ^{:stratum 0} acquired? [tx]
  (or (= :succeeded (:effect/state tx))
      (and (= :reconciled (:effect/state tx)) (true? (:effect/matched? tx)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} owned! [{:keys [directory] :as ports} {:keys [operation-id] :as live} basis]
  (let [effects (str directory "/effects")]
    (anomaly/let-ok [tx (effect/read-record effects operation-id)]
      (let [record (get-in tx [:effect/proposal :sandbox/intent])
            observed (acquisition/acquisition tx (:effect/observed tx))
            id (:effect/grant-id tx)]
        (if (and (uuid? id) (not= id operation-id) (= operation-id (:effect/id tx))
                 (= :effect/provision (:effect/class tx)) (acquired? tx) observed
                 (= basis (assoc (select-keys record [:operation-id :request :correlation])
                                 :scope (provision/scope record)))
                 (provision/bound-decision? tx))
          (anomaly/let-ok [confirmed (effect/confirm-unowned! effects tx)]
            (if (= tx confirmed)
              (grant/with-admission! directory [id]
                #(provision/accept! ports tx (fn [_ _] (binding-for record id observed)) live))
              (registry/refusal :unavailable :unavailable)))
          (registry/refusal :unauthorized :refused))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} lookup! [{:keys [ledger directory] :as ports} {:keys [context operation-id] :as live}]
  ;; Match dispatch lock order. A busy owner withholds delivery.
  (anomaly/let-ok [basis (lookup/provision-input! ledger context operation-id)]
    (if (and (= :isolation/shared-kernel (get-in live [:environment :environment/isolation]))
             (not (contains? (:environment live) :environment/placement-id))
             (= operation-id (:operation-id basis)))
      (grant/with-admission! directory [operation-id] #(owned! ports live basis))
      (registry/refusal :unauthorized :refused))))
