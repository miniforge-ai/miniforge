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
(ns ai.miniforge.sandbox-admission.issuer
  "Pin an operation before registering a nondelegable root grant."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.acquisition :as acquisition]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.provision :as provision]
   [ai.miniforge.sandbox-admission.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} denied []
  (registry/refusal :unauthorized :refused))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} issue! [{:keys [ledger directory worker]} key r live now]
  (let [op (:operation-id r)
        payload (provision/proposal r live)
        opts {:principal (str (get-in r [:actor :principal])) :scope (provision/scope r) :effect-class :effect/provision
              :expires-at (:expires-at live) :constraints {:constraint/max-count 1} :delegable? false}]
    (anomaly/let-ok [issued (grant/issue opts now)
                     id (:grant/id issued)
                     pin {:grant-id id :proposal payload}
                     _ (store/write-entry! ledger key nil pin)
                     ;; Only the winner of the root insertion may choose a dispatch mode.
                     ;; Confirm it before publishing a claimable proposal.
                     _ (when worker (store/write-entry! ledger [:sandbox/worker op] nil (assoc worker :grant-id id)))
                     _ (when-not (acquisition/claimable? ledger op id worker) (denied))
                     envelope (effect/sign-envelope {:envelope/id op :envelope/decision :allow :sandbox/basis payload})
                     _ (effect/save-signed-proposal! (str directory "/effects") nil
                                                     {:effect-id op :effect-class :effect/provision :grant-id id
                                                      :envelope-id op :envelope envelope :proposal payload} now)
                     _ (grant/register! directory issued)]
      pin)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare! [{:keys [ledger directory clock] :as ports}
                              {:keys [context request operation-id expires-at] :as live}]
  (let [key [:sandbox/root operation-id]
        intent-key (intent/key-for context request)
        row (store/read-entry ledger intent-key)
        r (:ledger/entry row)]
    (anomaly/let-ok [_ (registry/existing! ledger intent-key context request row)
                     now (clock)
                     _ (when-not (and (= 1 (:ledger/revision row))
                                      (provision/authorized? r live now)) (denied))
                     stored (registry/confirmed-read! ledger key)
                     _ (when-not (or (= store/absent stored) (= 1 (:ledger/revision stored))) (denied))
                     pin (if (= stored store/absent)
                           ;; A busy recovery must leave both allocation slots unused.
                           (grant/with-admission! directory [operation-id] #(issue! ports key r live now))
                           (:ledger/entry stored))
                     id (:grant-id pin)
                     _ (when-not (and (uuid? id) (= (:proposal pin) (provision/proposal r live))) (denied))
                     tx (effect/read-record (str directory "/effects") operation-id)]
      (if (and (= id (:effect/grant-id tx)) (= :proposed (:effect/state tx))
               (= operation-id (:effect/id tx)) (= :effect/provision (:effect/class tx))
               (acquisition/claimable? ledger operation-id id (:worker ports))
               (provision/bound-decision? tx)
               (= (:proposal pin) (:effect/proposal tx)))
        (anomaly/let-ok [_ (effect/confirm-unowned! (str directory "/effects") tx)
                         current (grant/confirmed-issuance! directory id)]
          (if (provision/fresh? r expires-at id current (clock))
            {:operation-id operation-id :grant-id id}
            (denied)))
        (denied)))))
