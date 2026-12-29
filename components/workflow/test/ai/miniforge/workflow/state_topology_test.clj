;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.state-topology-test
  (:require [ai.miniforge.workflow.state-topology :as topology]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} states [pipeline]
  (:states (topology/build-raw-states {:workflow/id :topology :workflow/pipeline pipeline})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} limited?
  "True when a failure in STATE-ID is checked against the redirect budget."
  [pipeline state-id]
  (some #{:budget/redirects-spent?}
        (map :guard (get-in (states pipeline) [state-id :on :phase/fail]))))

(deftest ^{:stratum 1} empty-workflow-retains-running-and-paused-lifecycle
  (let [table (states [])]
    (is (= :running (get-in table [:pending :on :start])))
    (is (= :completed (get-in table [:running :on :complete])))
    (is (= :running (get-in table [:paused :on :resume])))))

(deftest ^{:stratum 1} explicit-success-and-terminal-fallback-preserve-state-identities
  (let [table (states [{:phase :plan :on-success :done} {:phase :implement} {:phase :done}])]
    (is (= :phase-0-plan (get-in table [:pending :on :start])))
    (is (= :phase-2-done (get-in table [:phase-0-plan :on :phase/succeed])))
    (is (= :phase-1-implement (get-in table [:paused-phase-1-implement :on :resume])))
    (is (= :completed (get-in table [:phase-2-done :on :phase/succeed])))
    (is (not (contains? table :running)))))

(deftest ^{:stratum 1} guarded-redirect-keeps-infrastructure-retry-before-terminal-and-budget
  (let [table (states [{:phase :implement} {:phase :review :on-fail :implement}])
        branches (get-in table [:phase-1-review :on :phase/fail])]
    (is (= [:verdict/infra-retriable? :verdict/terminal? :budget/redirects-spent? nil nil]
           (mapv :guard branches)))
    (is (= [:phase-1-review :failed :failed :phase-0-implement :failed] (mapv :target branches)))
    (is (= [[:infra/inc-count] nil [:redirect/mark-spent] [:redirect/inc-count] nil]
           (mapv :actions branches)))))

(deftest ^{:stratum 1} test-a-redirect-that-cannot-come-back-always-runs
  (testing "given :on-fail names a later phase that never returns → no verdict or budget stands before it"
    (let [table (states [{:phase :draft} {:phase :publish :on-fail :undo :on-success :done}
                         {:phase :undo} {:phase :done}])
          branches (get-in table [:phase-1-publish :on :phase/fail])]
      (is (= [:verdict/infra-retriable? nil] (mapv :guard branches)))
      (is (= [:phase-1-publish :phase-2-undo] (mapv :target branches)))
      (is (nil? (:actions (peek branches)))))))

(deftest ^{:stratum 1} test-a-failure-without-on-fail-ends-the-run
  (testing "given no :on-fail → the failure is retried as infrastructure or ends the run"
    (let [table (states [{:phase :acme/draft} {:phase :done}])
          branches (get-in table [:phase-0-draft :on :phase/fail])]
      (is (= [:verdict/infra-retriable? nil] (mapv :guard branches)))
      (is (= [:phase-0-draft :failed] (mapv :target branches))))))

(deftest ^{:stratum 1} test-terminal-phase-completes-and-keeps-its-failure-target
  (testing "given a terminal phase → success completes the run and failure follows :on-fail"
    (let [table (states [{:phase :plan :terminal? true :on-fail :done} {:phase :done}])]
      (is (= :completed (get-in table [:phase-0-plan :on :phase/succeed])))
      (is (= :phase-1-done (:target (peek (get-in table [:phase-0-plan :on :phase/fail]))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-phase-that-can-loop-on-failure-is-limited
  (testing "given phase names the engine does not know → a redirect that can come back is limited"
    (is (limited? [{:phase :acme/draft} {:phase :acme/check :on-fail :acme/draft}] :phase-1-check)
        "back to an earlier phase")
    (is (limited? [{:phase :acme/draft :on-fail :acme/draft}] :phase-0-draft)
        "back to itself")
    (is (limited? [{:phase :check :on-fail :repair} {:phase :publish :on-success :done}
                   {:phase :repair :on-success :check} {:phase :done}]
                  :phase-0-check)
        "forward to a phase that returns on success")))

(comment
  (states [{:phase :acme/draft} {:phase :acme/check :on-fail :acme/draft}]))
