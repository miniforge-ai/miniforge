;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.suite-test
  "What the suite does with an adapter around a need's checks."
  (:require
   [ai.miniforge.hosting-target.suite :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} results-of
  "The results of a need whose checks are `checks`, on an adapter that
   `close!` closes, both functions of no arguments."
  [checks close!]
  (fs/with-temp-dir [directory {}]
    (let [adapter {:adapter/name `any/adapter :adapter/open (fn [_settings _directory] {:close! close!})}
          need {:need/id :any :need/checks [:check/one] :need/run (fn [_adapter] (checks))}]
      (doall (sut/results {:any adapter} directory need)))))

(def ^{:private true :stratum 0} passing
  "Checks that pass."
  (constantly [{:check/id :check/one :check/outcome :check/passed}]))

(defn- ^{:stratum 0} throwing
  "A function that throws `throwable`."
  [throwable]
  (fn [] (throw throwable)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-adapter-is-closed-after-its-checks-test
  (doseq [[given checks status] [["checks that pass" passing :status/pass]
                                 ["a fixture that throws" (throwing (ex-info "broken" {})) :status/fail]
                                 ["a fixture that fails an assertion" (throwing (AssertionError. "broken")) :status/fail]]]
    (testing (str "given " given " → the adapter is closed after them")
      (let [steps (atom [])
            step! (partial swap! steps conj)
            results (results-of #(do (step! :checked) (checks)) #(step! :closed))]
        (is (= [[:checked :closed] [status]] [@steps (map :criterion/status results)]))))))

(deftest ^{:stratum 1} a-close-that-fails-hides-no-failure-test
  (let [close! (throwing (IllegalStateException. "not closed"))]
    (doseq [[given checks reported] [["checks that pass" passing "java.lang.IllegalStateException"]
                                     ["a fixture that throws" (throwing (ex-info "broken" {})) "clojure.lang.ExceptionInfo"]]]
      (testing (str "given " given " and an adapter that fails to close → each check failed, and names the first failure")
        (is (= [[:status/fail reported]]
               (map (juxt :criterion/status (comp :thrown :check/detail :criterion/observed)) (results-of checks close!))))))
    (testing "given a fixture that ends in a fatal error and an adapter that fails to close → that error ends the run"
      (is (thrown-with-msg? Error #"^fatal$" (results-of (throwing (Error. "fatal")) close!))))))
