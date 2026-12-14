;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.conformance.interface-test
  (:require
   [ai.miniforge.conformance.interface :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} each-check-gets-a-fresh-target-and-its-own-outcome-test
  (let [made (atom 0)]
    (is (= [{:check/id :a :check/outcome :check/passed :check/detail {:target 1}}
            {:check/id :b :check/outcome :check/failed :check/detail {:target 2}}
            {:check/id :c :check/outcome :check/unrun :check/detail {}}
            {:check/id :d :check/outcome :check/failed
             :check/detail {:thrown "clojure.lang.ExceptionInfo"}}
            {:check/id :e :check/outcome :check/passed :check/detail {:target 5}}]
           (sut/run [[:a (fn [target] [true {:target target}])]
                     [:b (fn [target] [nil {:target target}])]
                     [:c (constantly nil)]
                     [:d (fn [_] (throw (ex-info "SECRET" {})))]
                     [:e (fn [target] [true {:target target}])]]
                    #(swap! made inc))))))

(deftest ^{:stratum 0} a-broken-assertion-fails-its-own-check-test
  (testing "given a check whose assertion breaks → it is failed, and the next check still runs"
    (is (= [{:check/id :a :check/outcome :check/failed :check/detail {:thrown "java.lang.AssertionError"}}
            {:check/id :b :check/outcome :check/passed :check/detail {}}]
           (sut/run [[:a (fn [target] (assert (nil? target)))] [:b (constantly [true {}])]]
                    (constantly {}))))))

(deftest ^{:stratum 0} a-target-that-cannot-be-made-fails-every-check-test
  (testing "given a target maker that throws → each check is failed, none is skipped"
    (is (= [[:a :check/failed] [:b :check/failed]]
           (map (juxt :check/id :check/outcome)
                (sut/run [[:a (constantly [true {}])] [:b (constantly nil)]]
                         #(throw (ex-info "down" {}))))))))
