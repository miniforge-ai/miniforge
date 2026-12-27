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
(ns ai.miniforge.sandbox-admission.provision
  "Verify current standalone authority before claiming and launching an acquisition."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.sandbox-admission.access :as access]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.registry :as registry]
   [ai.miniforge.sandbox-admission.authority :as authority])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bound-decision? [tx]
  (let [envelope (:effect/envelope tx)]
    (and (= (:effect/id tx) (:effect/envelope-id tx) (:envelope/id envelope))
         (= :allow (:envelope/decision envelope))
         (= (:effect/proposal tx) (:sandbox/basis envelope))
         (effect/envelope-signed? envelope))))

(defn ^{:stratum 0} scope [r]
  {:environment/tenant-id (get-in r [:actor :tenant])
   :environment/run-id (:environment-run r)
   :environment/task-id (:environment-task r)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authorized? [r {:keys [operation-id context environment request expires-at]} now]
  (and (instance? Instant now)
       (= :human (get-in context [:principal :principal/kind]))
       (= operation-id (:operation-id r))
       (= (:actor r) (intent/actor context))
       (= request (:request r))
       (= (:revision r) (get-in context [:snapshot :revision]))
       (= (:mapping-revision r) (get-in context [:snapshot :mapping-revision]))
       (= (:plan-digest request) (:environment/template-hash environment))
       (= (:environment/principal-id environment) (get-in r [:actor :principal]))
       (= (scope r) (select-keys environment (keys (scope r))))
       (not (contains? environment :environment/namespace-key?))
       (= expires-at (:environment/expires-at environment))
       (.isBefore ^Instant now ^Instant expires-at)
       (access/creatable? context r)))

(defn ^{:stratum 1} proposal [r {:keys [target environment]}]
  (merge (scope r)
         {:sandbox/intent r :sandbox/target target :sandbox/environment environment}))

(defn ^{:stratum 1} fresh? [r deadline id current now]
  (and (instance? Instant now) (grant/valid? current) (grant/signed? current)
       (= id (:grant/id current)) (= deadline (:grant/expires-at current))
       (not (.isBefore ^Instant now (:grant/issued-at current)))
       (.isBefore ^Instant now ^Instant deadline)
       (nil? (:grant/parent-id current)) (false? (:grant/delegable? current))
       (= :effect/provision (:grant/effect-class current))
       (= (str (get-in r [:actor :principal])) (:grant/principal current))
       (= {:constraint/max-count 1} (:grant/constraints current))
       (= (scope r) (:grant/scope current))
       (grant/authorized? (grant/authorize current {:effect/scope (scope r) :usage/count 1} now))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} accept! [{:keys [ledger directory clock] :as ports} tx run! live]
  (let [r (get-in tx [:effect/proposal :sandbox/intent])
        id (:effect/grant-id tx)]
    (if (authority/valid? [ports live])
      (anomaly/let-ok [source (registry/confirmed-read! ledger (intent/key-for (:context live) (:request live)))
                       pinned (registry/confirmed-read! ledger [:sandbox/root (:effect/id tx)])
                       current (grant/confirmed-issuance! directory id)
                       deadline (:expires-at live)]
        (if (and (= (:ledger/entry source) r)
                 (= (:effect/id tx) (:operation-id r))
                 (= 1 (:ledger/revision source) (:ledger/revision pinned))
                 (= {:grant-id id :proposal (:effect/proposal tx)} (:ledger/entry pinned))
                 (= (:effect/proposal tx) (proposal r live))
                 (authorized? r live (clock))
                 (fresh? r deadline id current (clock)))
          (run! current deadline)
          (registry/refusal :unauthorized :refused)))
      (registry/refusal :unauthorized :refused))))
