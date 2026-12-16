;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.policy-apply-reservation-test
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.opsv-issuance-fixtures :as issuance]
            [ai.miniforge.execution-grant.opsv-scope-fixtures :as fixtures]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} marked [scope]
  (assoc scope :opsv/policy-apply nil))

(defn- ^{:stratum 0} verdict [grant-record scope]
  (let [usage {:effect/scope scope :usage/count 1}]
    (:grant/outcome (grant/authorize grant-record usage fixtures/now))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-reserved-class-and-binding-cannot-be-issued
  (doseq [[class scope] [[:effect/policy-apply {}] [:effect/deploy (marked {})]]]
    (let [result (grant/issue (fixtures/options class scope) fixtures/now)]
      (is (= :unauthorized (:anomaly/type result)))
      (is (nil? (:grant/signature result))))))

(deftest ^{:stratum 1} test-existing-issuer-profiles-do-not-accept-policy-apply
  (let [trial (issuance/request :effect/deploy :trial-apply)]
    (doseq [request [(assoc trial :effect/class :effect/policy-apply) (marked trial)]]
      (is (= :invalid-input (:anomaly/type (grant/issue-for-effect nil request fixtures/now)))))))

(deftest ^{:stratum 1} test-delegation-cannot-introduce-the-reserved-binding
  (let [parent (fixtures/issued :effect/deploy {} {:delegable? true})
        child (dissoc (fixtures/options :effect/deploy (marked {})) :effect-class)
        control (assoc child :scope {})]
    (is (grant/signed? (grant/delegate parent control fixtures/now)))
    (is (= :unauthorized (:anomaly/type (grant/delegate parent child fixtures/now))))))

(deftest ^{:stratum 1} test-permanent-apply-does-not-fall-back-to-generic-authorization
  (let [deploy (fixtures/issued :effect/deploy {})
        apply-record (assoc deploy :grant/effect-class :effect/policy-apply)]
    (is (= :authorized (verdict deploy {})))
    (is (= :scope-mismatch (verdict deploy (marked {}))))
    (is (grant/valid? apply-record))
    (is (= :scope-mismatch (verdict apply-record {})))
    (is (= :absent (verdict nil (marked {}))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.policy-apply-reservation-test))
