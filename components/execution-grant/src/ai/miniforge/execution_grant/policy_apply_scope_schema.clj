;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.policy-apply-scope-schema
  "Exact N10 binding data for a permanent Kubernetes policy intent."
  (:require [ai.miniforge.execution-grant.opsv-scope-schema :as opsv]
            [ai.miniforge.kubernetes-target.interface :as target]
            [clojure.string :as str]))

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

(defn- ^{:stratum 0} resource-name [{:keys [api-version kind namespace name]}]
  (let [[group version] (str/split api-version #"/" 2)]
    [(when version group) kind namespace name]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} distinct-resources? [resources]
  ;; Versions of a served API group address the same named object.
  (let [names (into #{} (map resource-name) resources)]
    (= (count resources)
       (count names)
       (count (into #{} (map :uid) resources)))))

(def ^{:stratum 1 :private true} common-fields
  [[:candidate/hash opsv/Hash]
         [:opsv/policy-hash opsv/Hash]
         [:opsv/evidence-bundle-id :uuid]
         [:verification/report pinned-artifact]
         [:rollback/plan pinned-artifact]
         [:opsv/target-environment target/IdentityText]
         [:runtime/target target/Target]
         [:kubernetes/context target/IdentityText]
         [:opsv/payload-hash opsv/Hash]
         [:opsv/postconditions-hash opsv/Hash]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Scope
  (let [base (into [:map {:closed true}
                    [:opsv/resources [:and [:vector {:min 1} resource-preconditions] [:fn distinct-resources?]]]]
                   common-fields)]
    [:map {:closed true}
     [:workflow-run/id :uuid]
     [:effect/id :uuid]
     [:opsv/policy-apply
      [:multi {:dispatch :opsv/operation}
       [:apply (conj base [:opsv/operation [:= :apply]])]
       [:rollback (conj base [:opsv/operation [:= :rollback]] [:rollback/original-apply-id :uuid])]]]]))
