;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.append-orderings-test
  "Integration: appends to one sink at once, in every order of their store
   and ledger calls, or in many. Runs longer than a unit test may."
  (:require
   [ai.miniforge.audit-sink.append-orderings :as orderings]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} failures [:write/not-made :write/answer-lost :write/late])

(def ^{:stratum 0} two [{:event :a} {:event :b}])

(def ^{:private true :stratum 0} most-orders
  "More orders than two appends have: 2,330. A fault that makes a caller try
   again adds so many that trying them all would not end."
  5000)

(def ^{:stratum 0} orders-of-each "Random orders tried for each way one write can fail." 150)

(def ^{:stratum 0} orders-of-three "Random orders tried of three appends with two failed writes." 1000)

(def ^{:stratum 0} writes-of-three "The fewest ledger writes that three appends make." 6)

(defn- ^{:stratum 0} wrong-orders
  "The problems found by seed, where `(run seed)` is ordered by `seed`."
  [seeds run]
  (into {} (for [seed (range seeds)
                 :let [found (orderings/problems (run seed) (orderings/random-order seed))]
                 :when (seq found)]
             [seed found])))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} two-appends-in-every-order-are-each-stored-once-test
  (testing "given two appends at once and no failure, in every order → each record is stored once"
    (let [found (take most-orders (orderings/every-order (partial orderings/problems {:records two})))]
      (is (< 1000 (count found) most-orders))
      (is (= #{[]} (set found))))))

(deftest ^{:stratum 1} a-late-write-at-any-moment-loses-and-repeats-nothing-test
  (doseq [failure failures
          nth-write [1 2]]
    (testing (str "given one append and " failure " for write " nth-write ", in every order → its record is stored once")
      (let [found (take most-orders (orderings/every-order (partial orderings/problems {:records (take 1 two) :faults {nth-write failure}})))]
        (is (< (count found) most-orders))
        (is (= #{[]} (set found)))
        (is (or (not= :write/late failure) (< 1 (count found))) "the next append meets the write before, during and after")))))

(deftest ^{:stratum 1} a-failed-ledger-write-loses-and-repeats-nothing-test
  (doseq [failure failures
          nth-write [1 2 3 4]]
    (testing (str "given two appends at once and " failure " for write " nth-write " → each record is stored once")
      (is (= {} (wrong-orders orders-of-each (constantly {:records two :faults {nth-write failure}})))))))

(deftest ^{:stratum 1} three-appends-with-two-failed-writes-are-each-stored-once-test
  (testing "given three appends at once and two failed writes → each record is stored once"
    (is (= {} (wrong-orders orders-of-three
                            (fn [seed]
                              (let [any (orderings/random-order (- seed))
                                    nth-write (any writes-of-three)
                                    another (mod (+ nth-write 1 (any (dec writes-of-three))) writes-of-three)
                                    failure #(nth failures (any (count failures)))]
                                {:records (conj two {:event :c})
                                 :faults {(inc nth-write) (failure) (inc another) (failure)}})))))))
