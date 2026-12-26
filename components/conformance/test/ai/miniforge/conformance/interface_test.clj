;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.conformance.interface-test
  (:require
   [ai.miniforge.conformance.core :as core]
   [ai.miniforge.conformance.interface :as sut]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.util.concurrent CountDownLatch TimeUnit]))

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

(deftest ^{:stratum 0} an-interrupt-ends-the-run-test
  (doseq [[given check!] [["throws an interrupt" #(throw (InterruptedException.))]
                          ["throws an exception that an interrupt caused" #(throw (ex-info "stopped" {} (InterruptedException.)))]
                          ["fails an assertion that keeps an interrupt as suppressed"
                           #(throw (doto (AssertionError. "broken") (.addSuppressed (InterruptedException.))))]
                          ["answers, and leaves its thread interrupted" #(do (.interrupt (Thread/currentThread)) [false {}])]]]
    (testing (str "given a check that " given " → an interrupt is thrown, the thread stays interrupted, and no later check runs")
      (let [later (atom 0)
            checks [[:a (fn [_] (check!))] [:b (fn [_] (swap! later inc) [true {}])]]
            ended (try (sut/run checks (constantly {})) (catch InterruptedException _ :interrupted))
            ;; Read before `is`, which can clear the flag.
            interrupted? (Thread/interrupted)]
        (is (= [:interrupted true 0] [ended interrupted? @later]))))))

(deftest ^{:stratum 0} a-target-that-cannot-be-made-fails-every-check-test
  (testing "given a target maker that throws → each check is failed, none is skipped"
    (is (= [[:a :check/failed] [:b :check/failed]]
           (map (juxt :check/id :check/outcome)
                (sut/run [[:a (constantly [true {}])] [:b (constantly nil)]]
                         #(throw (ex-info "down" {}))))))))

(defn- ^{:stratum 0} waiting-for
  "Caller `n`: it counts down `others`, then gives `n` and whether all the
   others counted down within a second."
  [^CountDownLatch others n]
  (fn []
    (.countDown others)
    [n (.await others 1 TimeUnit/SECONDS)]))

(deftest ^{:stratum 0} a-caller-that-does-not-return-is-interrupted-test
  (let [stopped (promise)
        stuck (fn [] (try @(promise) (catch InterruptedException _ (deliver stopped :stopped))))]
    (is (= [nil :answer] (deref (future (sut/at-once [stuck (constantly :answer)] 20)) 2000 :waiting)))
    (is (= :stopped (deref stopped 5000 :running)))))

(deftest ^{:stratum 0} a-wait-is-rounded-up-to-whole-milliseconds-test
  (testing "given nanoseconds left → enough whole milliseconds to reach the deadline"
    (is (= [0 0 1 1 2 20] (mapv (partial core/ms-left 0) [-5 0 1 1000000 1000001 20000000])))))

(defn- ^{:stratum 0} returned-after-any-deadline
  "`core/timed` for a caller that answers at once and is recorded as
   returning after every deadline: an answer the collector reaches in time,
   though it came too late."
  [f]
  [(f) Long/MAX_VALUE])

(deftest ^{:stratum 0} a-caller-that-throws-makes-the-race-throw-test
  (is (thrown? java.util.concurrent.ExecutionException
               (sut/at-once [(constantly :answer) #(throw (ex-info "down" {}))] 1000))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-answer-after-the-deadline-is-not-taken-test
  (testing "given an answer collected in time that returned after the deadline → nil"
    (with-redefs [core/timed returned-after-any-deadline]
      (is (= [nil] (sut/at-once [(constantly :late)] 10000))))))

(deftest ^{:stratum 1} callers-run-at-the-same-time-test
  (testing "given callers that each wait for all the others → none waits in vain, and results keep their order"
    (let [others (CountDownLatch. 3)]
      (is (= [[0 true] [1 true] [2 true]] (sut/at-once (map (partial waiting-for others) (range 3)) 5000))))))
