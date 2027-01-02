;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.native-recovery-step-test
  (:require [ai.miniforge.phase-opsv.boundary.native-recovery-step :as step]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io IOException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} scheduling-allowance-ms
  "Three seconds for a future to start on a loaded runner. The in-memory
   classifier does not sleep, poll Kubernetes or wait for provider I/O."
  3000)

(defn- ^{:stratum 0} attempt-failure! [interrupted? failure]
  (step/attempt! interrupted? #(throw failure)))

(defn- ^{:stratum 0} cyclic! [cause]
  (let [wrapper (IOException. cause)]
    (.initCause ^Throwable cause wrapper)
    wrapper))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observe-cycle [cause]
  (let [interrupted? (volatile! false)
        call (partial attempt-failure! interrupted? (cyclic! cause))
        value (cleanup/on-failure! call identity)]
    [(if (identical? value cause) :original (get-in value [:anomaly/data :recovery/reason]))
     @interrupted? (Thread/interrupted)]))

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} recovery-cannot-hang-on-cyclic-causes
  (doseq [[cause expected] [[(IOException.) [:unconfirmed false false]]
                            [(InterruptedException.) [:interrupted true false]]
                            [(Error.) [:original false false]]]]
    (let [worker (future (observe-cycle cause))]
      (try+ (is (= expected (deref worker scheduling-allowance-ms ::timeout)))
            (finally (future-cancel worker))))))

(comment ::defer-interruption-until-settlement)
