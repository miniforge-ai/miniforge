;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.llm.cancellation-test
  "A nested cancel check composes with the enclosing one, so a nested run
   cannot drop its parent's cancel or deadline."
  (:require
   [ai.miniforge.llm.cancellation :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cancelled-under
  "Whether a stream checked under OUTER, then INNER, cancel checks is
   cancelled."
  [outer inner]
  (sut/call-with-cancel-signal (constantly outer)
                               #(sut/call-with-cancel-signal (constantly inner)
                                                             (fn [] (some? (sut/cancelled-timeout 0))))))

(deftest ^{:stratum 0} test-no-cancel-check-means-not-cancelled
  (testing "given no cancel check → the call is not cancelled"
    (is (nil? (sut/cancelled-timeout 0)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-nested-cancel-check-keeps-the-enclosing-one
  (testing "given the parent's check cancels → the inner call is cancelled"
    (is (true? (cancelled-under true false))))
  (testing "given only the inner check cancels → the inner call is cancelled"
    (is (true? (cancelled-under false true))))
  (testing "given neither check cancels → the inner call is not cancelled"
    (is (false? (cancelled-under false false))))
  (testing "given the parent's check cancels → a future the inner call starts sees it"
    (is (true? (sut/call-with-cancel-signal (constantly true)
                                            #(sut/call-with-cancel-signal
                                              (constantly false)
                                              (fn [] @(future (some? (sut/cancelled-timeout 0))))))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.llm.cancellation-test))
