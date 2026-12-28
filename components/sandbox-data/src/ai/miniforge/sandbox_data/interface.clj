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
(ns ai.miniforge.sandbox-data.interface
  "API surface class 1 (internal domain boundary).
   Reproducible orders data for the trusted Sandbox service. The application
   reader is an in-process Clojure callback. Inputs and results use EDN."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.orders :as orders]
   [ai.miniforge.sandbox-data.placement :as placement]
   [ai.miniforge.sandbox-data.readiness :as readiness]
   [ai.miniforge.sandbox-data.storage :as storage]
   [ai.miniforge.sandbox-definition.interface :as definition]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check [db requested valid-arguments?]
  (let [scope (dataset/normalize requested)]
    (cond
      (not (dataset/valid-scope? scope)) (dataset/invalid :scope)
      (not valid-arguments?) (dataset/invalid :arguments)
      (and (satisfies? store/LedgerStore db) (satisfies? store/ReplaceEntry db)
           (or (not (ledger/durable? db)) (satisfies? store/ConfirmEntry db))) scope
      :else (dataset/invalid :storage))))

(defn ^{:stratum 0} orders-catalog
  "Return fresh canonical data entries to combine with the trusted service catalog."
  []
  (orders/catalog))

(defn ^{:stratum 0} orders-baseline
  "Rebuild the approved recipe from the built-in catalog. The caller must
   revalidate the whole plan and separately authorize seeding or reset.
   The empty profile uses the schema from the pinned service artifact."
  [resolved-plan]
  (let [plan (dataset/normalize resolved-plan)]
    (if (dataset/valid-plan? plan)
      (dataset/baseline (update plan :pins dataset/normalize))
      (dataset/invalid :recipe))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-orders-plan
  "Use before approval or allocation. Resolve the current trusted catalog and
   target, then reproduce the baseline before returning the candidate plan.
   Supply the approved digest on revalidation. No storage or provider calls."
  ([limits text catalog target]
   (anomaly/let-ok [resolved (definition/resolve-plan limits text catalog target)
                    _ (orders-baseline (:plan resolved))]
     resolved))
  ([limits text catalog target approved-digest]
   (anomaly/let-ok [resolved (definition/resolve-plan limits text catalog target approved-digest)
                    _ (orders-baseline (:plan resolved))]
     resolved)))

(defn ^{:stratum 1} outstanding-orders
  "Join unpaid orders to their customers from the current committed revision.
   The service supplies the authenticated tenant, environment and approved
   baseline fingerprint in scope. Access checks precede every store operation."
  [db scope]
  (anomaly/let-ok [scope (check db scope true)]
    (storage/outstanding db scope)))

(defn ^{:stratum 1} pay-order!
  "Record a payment at the expected application revision."
  [db scope id revision]
  (anomaly/let-ok [scope (check db scope (and (int? id) (pos-int? revision)))]
    (storage/pay! db scope id revision)))

(defn ^{:stratum 1} seed-orders!
  "Initialize an unused store from a revalidated plan for create or clone.
   Each environment needs separate storage, credentials and a live lease."
  [db scope plan]
  (anomaly/let-ok [scope (check db scope true)
                   baseline (orders-baseline plan)]
    (storage/seed! db scope baseline)))

(defn ^{:stratum 1} reset-orders!
  "Restore the approved baseline at one revision. Before calling, the
   controller must authorize and confirm reset, fence access and quiesce writers."
  [db scope plan revision]
  (anomaly/let-ok [scope (check db scope (pos-int? revision))
                   baseline (orders-baseline plan)]
    (storage/replace! db scope baseline revision)))

(defn ^{:stratum 1} verify-orders!
  "Verify the seed or reset revision through an independent, trusted application read.
   The service must authorize first, pin the ledger, bind the reader to the
   current lease and hold the writer fence through its readiness decision.
   read! takes one fresh challenge and returns the authenticated application
   projection with challenge, tenant, environment, revision and orders.
   Enforce the plan deadline in the reader and return an anomaly on failure.
   A match confirms data only. It grants no access or provider readiness."
  [db scope plan revision read!]
  (if (and (pos-int? revision) (fn? read!))
    (anomaly/let-ok [scope (check db scope true)
                     baseline (orders-baseline plan)]
      (readiness/verify! db scope baseline revision read!))
    (dataset/invalid :verification)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} local-orders
  "Resolve the private local orders fixture for operator review. For dispatch
   supply the approved digest and fresh target observations. The workspace
   limit excludes both services. Require independent preflight, current
   authority and fresh per-environment credentials before allocation."
  ([input]
   (if (placement/compatible? input)
     (let [{:keys [image text limits target]} input
           {:keys [services catalog]} (placement/inputs image)]
       (anomaly/let-ok [result (resolve-orders-plan limits text catalog target)]
         (if-let [workspace (placement/workspace (:plan result) services)]
           (assoc result :workspace workspace :services services)
           (dataset/invalid :placement))))
     (dataset/invalid :placement)))
  ([input approved]
   (anomaly/let-ok [review (local-orders input)]
     (if (= approved (:digest review)) review (dataset/invalid :placement)))))
