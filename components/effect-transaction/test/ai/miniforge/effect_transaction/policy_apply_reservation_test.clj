;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.effect-transaction.policy-apply-reservation-test
  (:require [ai.miniforge.effect-transaction.fixtures :as fixtures]
            [ai.miniforge.effect-transaction.interface :as effect]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} propose! [directory class proposal]
  (effect/propose! directory {:effect-class class :proposal proposal} fixtures/now))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-legacy-refusal! [class proposal]
  (let [directory (fixtures/tmp-dir)
        value (propose! directory class proposal)
        fired? (atom false)
        committed (effect/commit! directory value :authority/unenforced fixtures/no-usage
                                  fixtures/now (partial fixtures/record-success! fired?))]
    (is (= :proposed (:effect/state value)))
    (is (= :failed (:effect/state committed)))
    (is (= committed (effect/read-record directory (:effect/id value))))
    (is (false? @fired?))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reserved-class-refuses-legacy-unenforced-commit
  (check-legacy-refusal! :effect/policy-apply {}))

(deftest ^{:stratum 2} test-deploy-with-a-reserved-binding-refuses-legacy-unenforced-commit
  (check-legacy-refusal! :effect/deploy {:opsv/policy-apply nil}))

(comment (clojure.test/run-tests 'ai.miniforge.effect-transaction.policy-apply-reservation-test))
