;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.effect-transaction.policy-apply-reservation-test
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.effect-transaction.fixtures :as fixtures]
            [ai.miniforge.effect-transaction.interface :as effect]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} propose! [directory class proposal]
  (effect/propose! directory {:effect-class class :effect-id (:effect/id proposal) :proposal proposal} fixtures/now))

(defn- ^{:stratum 0} reference [material]
  {:artifact/id (random-uuid) :content/hash (hash/content-hash material)})

(defn- ^{:stratum 0} target-resource []
  {:api-version "apps/v1" :kind "Deployment" :namespace "operations" :name "service"
   :uid "workload-uid" :resource-version "42"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} proposal [operation]
  {:effect/id (random-uuid)
   :workflow-run/id (random-uuid)
   :opsv/policy-apply
   (cond-> {:opsv/operation operation
            :candidate/hash (hash/content-hash :candidate)
            :opsv/policy-hash (hash/content-hash :policy)
            :opsv/evidence-bundle-id (random-uuid)
            :verification/report (reference :report)
            :rollback/plan (reference :rollback-plan)
            :opsv/target-environment "staging"
            :runtime/target {:cluster "cluster" :namespace "operations"
                             :namespace-uid "ns-uid" :workload-uid "workload-uid"}
            :kubernetes/context "staging-context"
            :opsv/resources [(target-resource)]
            :opsv/payload-hash (hash/content-hash operation)
            :opsv/postconditions-hash (hash/content-hash :conditions)}
     (= :rollback operation) (assoc :rollback/original-apply-id (random-uuid)))})

(defn- ^{:stratum 1} check-legacy-refusal! [binding]
  (let [directory (fixtures/tmp-dir)
        value (propose! directory :effect/policy-apply binding)
        fired? (atom false)
        committed (effect/commit! directory value :authority/unenforced fixtures/no-usage
                                  fixtures/now (partial fixtures/record-success! fired?))]
    (is (= :proposed (:effect/state value)))
    (is (= :failed (:effect/state committed)))
    (is (= committed (effect/read-record directory (:effect/id value))))
    (is (false? @fired?))))

(defn- ^{:stratum 1} check-proposal-refusal! [class binding]
  (let [directory (fixtures/tmp-dir)
        result (propose! directory class binding)]
    (is (= :invalid-input (:anomaly/type result)))
    (is (empty? (effect/list-records directory)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reserved-class-refuses-legacy-unenforced-commit
  (doseq [operation [:apply :rollback]]
    (check-legacy-refusal! (proposal operation))))

(deftest ^{:stratum 2} test-generic-deploy-cannot-propose-permanent-apply
  (check-proposal-refusal! :effect/deploy (proposal :apply)))

(deftest ^{:stratum 2} test-apply-proposal-requires-each-approval-and-provider-binding
  (let [binding (proposal :apply)]
    (doseq [key (keys (:opsv/policy-apply binding))]
      (check-proposal-refusal! :effect/policy-apply (update binding :opsv/policy-apply dissoc key)))
    (doseq [path [[:verification/report :content/hash] [:rollback/plan :content/hash]
                  [:opsv/resources 0 :resource-version] [:opsv/resources 0 :uid]
                  [:opsv/resources 0 :namespace]]]
      (check-proposal-refusal! :effect/policy-apply
                               (assoc-in binding (into [:opsv/policy-apply] path) nil)))))

(deftest ^{:stratum 2} test-rollback-requires-a-distinct-original-apply-id
  (let [rollback (proposal :rollback)]
    (doseq [original [nil (:effect/id rollback)]]
      (check-proposal-refusal! :effect/policy-apply
                               (assoc-in rollback [:opsv/policy-apply :rollback/original-apply-id] original)))
    (check-proposal-refusal! :effect/policy-apply
                             (assoc-in rollback [:opsv/policy-apply :opsv/operation] :apply))))

(deftest ^{:stratum 2} test-policy-apply-refuses-conflicting-or-cross-namespace-preconditions
  (let [binding (proposal :apply)
        resources-path [:opsv/policy-apply :opsv/resources]
        resource (first (get-in binding resources-path))]
    (doseq [resources [[(assoc resource :namespace "foreign")]
                       [resource (assoc resource :resource-version "43")]
                       [resource (assoc resource :api-version "apps/v1beta2" :uid "replacement-uid")]
                       [resource (assoc resource :name "other-service")]]]
      (check-proposal-refusal! :effect/policy-apply (assoc-in binding resources-path resources)))))

(deftest ^{:stratum 2} test-policy-apply-refuses-a-different-transaction-effect-id
  (let [directory (fixtures/tmp-dir)
        result (effect/propose! directory {:effect-class :effect/policy-apply :effect-id (random-uuid)
                                            :proposal (proposal :apply)} fixtures/now)]
    (is (= :invalid-input (:anomaly/type result)))
    (is (empty? (effect/list-records directory)))))

(comment (clojure.test/run-tests 'ai.miniforge.effect-transaction.policy-apply-reservation-test))
