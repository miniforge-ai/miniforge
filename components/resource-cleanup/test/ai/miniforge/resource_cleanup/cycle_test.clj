;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.cycle-test
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cycle! []
  (let [root (java.io.IOException.)
        other (Exception.)]
    (.initCause root other)
    (.initCause other root)
    root))

;; Each probe is an in-memory call with no I/O or sleeps. Allow three
;; seconds for future scheduling and GC; a cause cycle never completes.
(def ^{:stratum 0 :private true} scheduling-allowance-ms 3000)

(defn- ^{:stratum 0} fail! [failure] (throw failure))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bounded [operation]
  ;; A test report must never print a cyclic Throwable, even on timeout.
  (let [worker (future (try (true? (operation)) (catch Throwable _ false)))]
    (try (deref worker scheduling-allowance-ms ::timeout)
         (finally (future-cancel worker)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} handles-only-thrown-values
  (let [failure (cycle!)
        fail (partial fail! failure)]
    (doseq [value [nil false failure]]
      (let [call #(cleanup/on-failure! (constantly value) (constantly ::unexpected))]
        (is (true? (bounded #(identical? value (call)))))))
    (is (true? (bounded #(identical? failure (cleanup/on-failure! fail identity)))))
    (is (true? (bounded #(= ::caught (cleanup/on-failure! fail (constantly ::caught))))))))

(deftest ^{:stratum 2} cyclic-operation-or-cleanup-failure-terminates
  (doseq [primary? [true false]]
    (let [failure (cycle!)
          releases (atom 0)
          operation #(when primary? (fail! failure))
          release #(do (swap! releases inc) (when-not primary? (fail! failure)))
          check #(try (cleanup/finish! operation release) false
                      (catch Throwable result (identical? failure result)))]
      (is (true? (bounded check)))
      (is (= 1 @releases)))))

(comment ::bounded-cyclic-cause-regression)
