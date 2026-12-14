;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.usage-test
  (:require
   [ai.miniforge.agent.usage :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} priced {:tokens 5 :cost-usd 0.05M})

(deftest ^{:stratum 0} a-cost-is-unreported-when-the-call-ran-without-one-test
  (doseq [[call unreported? why]
          [[{:tokens 5 :cost-usd 0.05M} false "priced"]
           [{:tokens 5} true "ran, no cost"]
           [{:tokens 0 :usage-unavailable? true} true "ran, nothing reported"]
           [{:tokens 0 :usage-unavailable? true :cost-usd 0.05M} false "its cost reported, not its usage"]
           [{:tokens 5 :cost-usd 0.05M :cost-unavailable? true} true "part of its cost"]
           [{:tokens 0} false "spent nothing"]
           [{:tokens nil} false "no token count"]]]
    (is (= unreported? (sut/cost-unreported? call)) why)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} calls-add-up-test
  (testing "given calls that reported all they spent → their sum, unmarked; a nil call is skipped"
    (is (= {:tokens 8 :cost-usd 0.08M :usage-unavailable? false :cost-unavailable? false}
           (sut/total [priced nil {:tokens 3 :cost-usd 0.03M}]))))
  (testing "given one call that did not → the sum is marked"
    (is (= {:tokens 8 :cost-usd 0.05M :usage-unavailable? false :cost-unavailable? true}
           (sut/total [priced {:tokens 3}])))
    (is (= {:tokens 5 :cost-usd 0.05M :usage-unavailable? true :cost-unavailable? true}
           (sut/total [{:usage-unavailable? true} priced]))))
  (testing "given no cost at all → none, rather than zero"
    (is (nil? (:cost-usd (sut/total [{:tokens 0}]))))))

(deftest ^{:stratum 1} metrics-show-only-what-is-known-or-marked-test
  (is (= {:decision :approved :tokens 5 :cost-usd 0.05M}
         (sut/with-spend {:decision :approved} (sut/total [priced]))))
  (is (= {:tokens 5 :usage-unavailable? true :cost-unavailable? true}
         (sut/with-spend {} (sut/total [{:tokens 5 :usage-unavailable? true}])))))
