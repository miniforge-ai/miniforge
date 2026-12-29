;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-effect-handoff-test
  (:require [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-response :as response]
            [ai.miniforge.phase-opsv.kubernetes-effect-handoff-test-support :as fixture]
            [clojure.test :refer [deftest is]])
  (:import [java.util.concurrent CompletableFuture TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-transport-start-returns-before-waiting-for-response
  (fixture/with-request
    (fn [{:keys [deadline pending started]}]
      (let [observations (atom 0)
            accepted #{transport/success-status}]
        (with-redefs [response/observe! (fn [config until future statuses]
                                          (is (= [fixture/settings deadline pending accepted]
                                                 [config until future statuses]))
                                          (swap! observations inc)
                                          :response)]
          (let [prepared (effect/prepare fixture/settings fixture/record)
                _ (is (empty? @started))
                submitted (effect/start! prepared)]
            (is (= [{:timeout fixture/remaining-at-launch-ms}] @started))
            (is (zero? @observations))
            (is (not (.isDone ^CompletableFuture pending)))
            (is (= :response (effect/observe! fixture/settings submitted accepted)))
            (is (= 1 @observations))
            (is (.isCancelled ^CompletableFuture pending))))))))

(deftest ^{:stratum 0} test-expiry-before-and-after-handoff-has-distinct-effects
  (fixture/with-request
    (fn [{:keys [remaining pending started]}]
      (let [prepared (effect/prepare fixture/settings fixture/record)]
        (reset! remaining 0)
        (is (nil? (effect/start! prepared)))
        (is (empty? @started))
        (reset! remaining 1)
        (let [submitted (effect/start! prepared)]
          (reset! remaining 0)
          (is (thrown? TimeoutException
                       (effect/observe! fixture/settings submitted #{transport/success-status})))
          (is (= [{:timeout 1}] @started))
          (is (.isCancelled ^CompletableFuture pending)))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-effect-handoff-test))
