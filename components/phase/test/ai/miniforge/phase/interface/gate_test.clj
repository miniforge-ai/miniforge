;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.interface.gate-test
  (:require [ai.miniforge.phase.interface.gate :as gate]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stopped
  "The error of a check stopped at its deadline."
  {:type :lint-failed :message "x was stopped.\npartial output" :check/unfinished "x was stopped."})

(def ^{:stratum 0} finding
  "The error of a check that found fault with the code."
  {:type :lint-failed :message "SL003 over budget"})

(deftest ^{:stratum 0} gate-failed-reads-denial-and-unacknowledged-decisions
  (is (gate/gate-failed? {:status :completed :phase/status :failed}))
  (is (gate/gate-failed? {:status :completed :phase/decision-unacknowledged {:anomaly/type :unavailable}}))
  (is (not (gate/gate-failed? {:status :failed})) "an agent failure is not a gate failure")
  (is (not (gate/gate-failed? {:status :completed :phase/decision-envelope {:envelope/decision :allow}})))
  (is (not (gate/gate-failed? nil))))

(deftest ^{:stratum 0} completed-bookkeeping-follows-the-gate-outcome
  (is (= :completed (gate/completed-status {:status :completed})))
  (is (= :failed (gate/completed-status {:status :completed :phase/status :failed})))
  (is (= {:phase {} :execution {:phases-completed [:scan]}}
         (gate/count-completed {:phase {}} :scan)))
  (is (= {:phase {:phase/status :failed}}
         (gate/count-completed {:phase {:phase/status :failed}} :scan))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} unfinished-reason-names-a-denial-that-judged-nothing
  (testing "given only checks that never finished, over one gate or two → why each did not"
    (is (= "x was stopped."
           (gate/unfinished-reason {:phase/gate-failures [{:gate :lint :errors [stopped]}]})))
    (is (= "x was stopped. x was stopped."
           (gate/unfinished-reason {:phase/gate-failures [{:gate :lint :errors [stopped]}
                                                          {:gate :other :errors [stopped]}]}))))
  (testing "given a finding beside it, in its gate or another, a gate that says nothing, or no denial → nil"
    (doseq [failures [[{:gate :lint :errors [stopped finding]}]
                      [{:gate :lint :errors [stopped]} {:gate :syntax :errors [finding]}]
                      [{:gate :lint :errors [stopped]} {:gate :syntax :errors []}]
                      []
                      nil]]
      (is (nil? (gate/unfinished-reason {:phase/gate-failures failures})) (pr-str failures)))))

(deftest ^{:stratum 1} code-failures-leaves-out-checks-that-never-finished
  (testing "given findings beside a stopped check → the findings, and no gate left without any"
    (is (= [{:gate :lint :errors [finding]}]
           (gate/code-failures [{:gate :lint :errors [stopped finding]}
                                {:gate :other :errors [stopped]}]))))
  (testing "given a gate that failed without saying why → kept as it is"
    (is (= [{:gate :syntax :errors []}] (gate/code-failures [{:gate :syntax :errors []}])))))

(comment
  (clojure.test/run-tests 'ai.miniforge.phase.interface.gate-test))
