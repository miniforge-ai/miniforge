;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.policy-apply-scope-schema
  "Exact N10 binding data for a permanent Kubernetes policy intent."
  (:require [ai.miniforge.execution-grant.opsv-scope-schema :as opsv]
            [ai.miniforge.kubernetes-target.interface :as target]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} pinned-artifact
  [:map {:closed true}
   [:artifact/id :uuid]
   [:content/hash opsv/Hash]])

(def ^{:stratum 0 :private true} resource-preconditions
  [:map {:closed true}
   [:api-version target/IdentityText]
   [:kind target/IdentityText]
   [:namespace target/IdentityText]
   [:name target/IdentityText]
   [:uid target/IdentityText]
   [:resource-version target/IdentityText]])

(defn- ^{:stratum 0} distinct-resources? [resources]
  (let [identity (juxt :api-version :kind :namespace :name)]
    (= (count resources)
       (count (into #{} (map identity) resources))
       (count (into #{} (map :uid) resources)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} operation-schema [operation additional-fields]
  (into [:map {:closed true}
         [:opsv/operation [:= operation]]
         [:candidate/hash opsv/Hash]
         [:opsv/policy-hash opsv/Hash]
         [:opsv/evidence-bundle-id :uuid]
         [:verification/report pinned-artifact]
         [:rollback/plan pinned-artifact]
         [:opsv/target-environment target/IdentityText]
         [:runtime/target target/Target]
         [:kubernetes/context target/IdentityText]
         [:opsv/resources [:and [:vector {:min 1} resource-preconditions] [:fn distinct-resources?]]]
         [:opsv/payload-hash opsv/Hash]
         [:opsv/postconditions-hash opsv/Hash]]
        additional-fields))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Scope
  [:map {:closed true}
   [:workflow-run/id :uuid]
   [:effect/id :uuid]
   [:opsv/policy-apply
    [:multi {:dispatch :opsv/operation}
     [:apply (operation-schema :apply [])]
     [:rollback (operation-schema :rollback [[:rollback/original-apply-id :uuid]])]]]])
