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
(ns ai.miniforge.agent-environments.delivery-fixture
  "Private standalone delivery under a single synthetic operator."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store])
  (:import (java.time Instant)
           (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} epoch (Instant/parse "2026-01-01T00:00:00Z"))

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} actor (random-uuid))

(def ^{:private true :stratum 0} project (random-uuid))

(def ^{:private true :stratum 0} person (random-uuid))

(def ^{:stratum 0} request
  {:key "orders_1" :version "1.0" :plan-ref "orders" :plan-digest (apply str (repeat 64 "a"))})

(defn ^{:stratum 0} open-store [root]
  (let [path (str root "/admission")
        open #(ledger/file-ledger path)
        expected (store/store-identity! (open) true)
        gate (Semaphore. Integer/MAX_VALUE)]
    (fn [] {:ledger (open) :expected expected :gate gate})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} snapshot [actions]
  {:revision 1 :mapping-revision 1 :controllers {actor person} :actions (set actions)})

(defn- ^{:stratum 1} checker [state principal action object]
  (if (and (= actor (:principal/id principal)) (= project (:project object))
           (= tenant (:tenant object)) (contains? (:actions state) action))
    :allow :deny))

(defn- ^{:stratum 1} targets []
  (let [ids {:project project :definition (random-uuid) :dataset (random-uuid)}
        object (fn [[k id]] [k {:tenant tenant :project project :id id :kind (keyword "sandbox" (name k))}])]
    (into {:plan (merge ids (select-keys request [:plan-ref :plan-digest]))} (map object ids))))

(defn- ^{:stratum 1} environment [record until]
  {:environment/contract-version env/contract-version :environment/isolation :isolation/shared-kernel
   :environment/tenant-id tenant :environment/principal-id actor :environment/expires-at until
   :environment/task-id (:environment-task record) :environment/run-id (:environment-run record)
   :environment/template-hash (:plan-digest request) :environment/policy-hash (apply str (repeat 64 "b"))
   :environment/limits {:limits/cpu-millicores 100 :limits/memory-mib 256 :limits/ephemeral-storage-mib 256}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} context
  {:principal {:principal/kind :human :principal/id actor :principal/tenant-id tenant :principal/display-name "Owner"}
   :caller "operator" :session (random-uuid) :targets (targets) :checker checker
   :snapshot (snapshot [:sandbox/create :sandbox/plan :sandbox/use :sandbox/read])})

(defn ^{:stratum 2} live [active-context record]
  (let [until (.plusSeconds ^Instant epoch 30)]
    {:context active-context :request request :operation-id (:operation-id record)
     :target (random-uuid) :policy :allow :expires-at until :environment (environment record until)}))

(comment (get-in context [:targets :plan]))
