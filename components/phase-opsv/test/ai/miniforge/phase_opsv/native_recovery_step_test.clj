;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.native-recovery-step-test
  (:require [ai.miniforge.phase-opsv.boundary.native-recovery-step :as step]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io IOException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} attempt-failure! [interrupted? failure]
  (step/attempt! interrupted? #(throw failure)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} recovery-propagates-the-original-fatal-error-test
  (let [fatal (AssertionError.)
        interrupted (doto (InterruptedException.) (.initCause fatal))]
    (doseq [failure [fatal (IOException. fatal) interrupted (IOException. interrupted)]]
      (let [thrown (try+ (attempt-failure! (volatile! false) failure)
                         (catch Throwable cause cause))]
        (is (identical? fatal thrown))))))

(deftest ^{:stratum 1} recovery-defers-interruption-but-not-ordinary-io-failures-test
  (let [interrupt (InterruptedException.)]
    (doseq [[failure reason] [[interrupt :interrupted]
                              [(IOException. interrupt) :interrupted]
                              [(IOException.) :unconfirmed]]]
      (let [interrupted? (volatile! false)
            outcome (attempt-failure! interrupted? failure)]
        (is (= reason (get-in outcome [:anomaly/data :recovery/reason])))
        (is (= (= :interrupted reason) @interrupted?))
        (is (not (Thread/interrupted)))))))
