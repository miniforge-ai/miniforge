;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.criteria-test
  (:require [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.hosting-target.cluster :as cluster]
            [ai.miniforge.hosting-target.criteria :as criteria]
            [ai.miniforge.hosting-target.fixtures :refer [config endpoint-runner results]]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} duplicate-check-results-cannot-qualify-test
  (let [found (results :cluster-egress)
        rows (criteria/suite-rows :cluster-egress [:isolation/shared-kernel]
                                  {:isolation/shared-kernel (conj found (first found))}
                                  {})
        statuses (into {} (map (juxt :criterion/id :criterion/status)) rows)]
    (is (= :status/fail (:cluster-egress/fixture-results statuses)))
    (is (= :status/unrun (:cluster-egress/egress-confined statuses)))))

(deftest ^{:stratum 0} the-gate-names-each-refusal-check-the-fixture-runs-test
  (testing "given no isolation level, so each refusal check is unrun → the gate names each one, and no other"
    (let [settings (assoc (cluster/settings config) :kubernetes/runtimes {})]
      (is (= (set (:cluster-refusal criteria/suites)) (set (map :check/id (kubernetes/run-refusal-checks settings endpoint-runner))))))))

(comment
  (criteria/gate))
