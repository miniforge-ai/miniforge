;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.suite-test
  "What the suite does with an adapter around a need's checks."
  (:require
   [ai.miniforge.hosting-target.suite :as sut]
   [ai.miniforge.resource-cleanup.interface :as resource-cleanup]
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
  (let [broken    (throwing (ex-info "broken" {}))
        assertion (throwing (AssertionError. "broken"))
        fatal     (throwing (Error. "fatal"))]
    (doseq [[given checks close! reported]
            [["checks that pass, and a close that throws" passing broken "clojure.lang.ExceptionInfo"]
             ["a fixture and a close that both throw" (throwing (IllegalStateException. "first")) broken "java.lang.IllegalStateException"]
             ["a fixture that throws, and a close that fails an assertion" broken assertion "clojure.lang.ExceptionInfo"]]]
      (testing (str "given " given " → each check failed, and names the first failure")
        (is (= [[:status/fail reported]]
               (map (juxt :criterion/status (comp :thrown :check/detail :criterion/observed)) (results-of checks close!))))))
    (doseq [[given checks close!] [["a fixture, and a close that throws" fatal broken]
                                   ["a close, after a fixture that fails an assertion" assertion fatal]
                                   ["a close, which throws it as the cause of an exception"
                                    passing (throwing (ex-info "wrapped" {} (Error. "fatal")))]
                                   ["a close, whose first step failed an assertion"
                                    passing #(resource-cleanup/finish! assertion fatal)]]]
      (testing (str "given a fatal error in " given " → that error ends the run")
        (is (thrown-with-msg? Error #"^fatal$" (results-of checks close!)))))
    (testing "given a fixture that is interrupted → the run ends"
      (try
        (is (thrown? InterruptedException (results-of (throwing (InterruptedException.)) (constantly nil))))
        ;; The run sets the thread's flag again. The next test starts without it.
        (finally (Thread/interrupted))))))
