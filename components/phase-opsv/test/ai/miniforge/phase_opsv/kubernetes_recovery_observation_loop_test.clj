;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-recovery-observation-loop-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-observation-loop :as observation]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} settings
  "A deterministic read clock, with only one minimal real pause on the eventual-success path."
  {:timeout-ms 1
   :poll-interval-ms 1})

(defn- ^{:stratum 0} next-remaining! [values _until]
  (let [remaining (first @values)]
    (swap! values rest)
    remaining))

(defn- ^{:stratum 0} eventually-confirmed! [calls]
  (if (= 1 (swap! calls inc)) :pending :confirmed))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} pending-native-state-is-reobserved-without-retrying-a-mutation-test
  (with-redefs [io/remaining-ms (constantly 1)]
    (let [calls (atom 0)
          result (observation/await! settings #{:confirmed} (partial eventually-confirmed! calls))]
      (is (= :confirmed result))
      (is (= 2 @calls)))))

(deftest ^{:stratum 1} deadline-after-a-pending-read-retains-the-actual-last-observation-test
  (let [values (atom [1 1 1 0])]
    (with-redefs [io/remaining-ms (partial next-remaining! values)]
      (let [result (observation/await! settings #{:confirmed} (constantly :pending))]
        (is (= :timeout (:anomaly/type result)))
        (is (= :pending (get-in result [:anomaly/data :recovery/last-observation])))
        (is (empty? @values))))))

(deftest ^{:stratum 1} a-confirming-observation-completed-after-the-deadline-cannot-establish-success-test
  (let [values (atom [1 0])]
    (with-redefs [io/remaining-ms (partial next-remaining! values)]
      (let [result (observation/await! settings #{:confirmed} (constantly :confirmed))]
        (is (= :timeout (:anomaly/type result)))
        (is (= :confirmed (get-in result [:anomaly/data :recovery/last-observation])))))))

(deftest ^{:stratum 1} an-admission-refusal-is-returned-without-retrying-provider-reads-test
  (let [refused (anomaly/anomaly :unauthorized "injected current admission refusal" {})]
    (doseq [remaining [1 0]]
      (let [values (atom [1 remaining 1 0])]
        (with-redefs [io/remaining-ms (partial next-remaining! values)]
          (is (identical? refused (observation/await! settings #{:confirmed} (constantly refused))))
          (is (= [1 0] (vec @values))))))))
