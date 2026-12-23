;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.criteria-test
  (:require [ai.miniforge.hosting-target.criteria :as criteria]
            [ai.miniforge.hosting-target.fixtures :refer [results]]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} duplicate-check-results-cannot-qualify-test
  (let [found (results :cluster-egress)
        rows (criteria/suite-rows :cluster-egress [:isolation/shared-kernel]
                                  {:isolation/shared-kernel (conj found (first found))}
                                  {})
        statuses (into {} (map (juxt :criterion/id :criterion/status)) rows)]
    (is (= :status/fail (:cluster-egress/fixture-results statuses)))
    (is (= :status/unrun (:cluster-egress/egress-confined statuses)))))

(comment
  (criteria/gate))
