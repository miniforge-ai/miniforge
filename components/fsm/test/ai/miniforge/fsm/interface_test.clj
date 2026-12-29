;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.fsm.interface-test
  "Tests for the FSM component."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.fsm.interface :as fsm]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Machine definition tests
;; ============================================================================
(deftest ^{:stratum 0} define-machine-basic-test
  (testing "define-machine creates a machine from config"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/states
                     {:idle {:on {:start :running}}
                      :running {:on {:stop :idle}}}})]
      (is (some? machine))
      (is (= :test (:id machine))))))

(deftest ^{:stratum 0} define-machine-with-context-test
  (testing "define-machine includes initial context"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/context {:counter 0}
                     :fsm/states
                     {:idle {:on {:start :running}}
                      :running {:type :final}}})]
      (is (= {:counter 0} (:context machine))))))

;; ============================================================================
;; Initialize tests
;; ============================================================================
(deftest ^{:stratum 0} initialize-test
  (testing "initialize returns initial state"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/context {:x 1}
                     :fsm/states {:idle {:on {:go :done}}
                                  :done {:type :final}}})
          state (fsm/initialize machine)]
      (is (= :idle (fsm/current-state state)))
      (is (= 1 (:x (fsm/context state)))))))

;; ============================================================================
;; Transition tests
;; ============================================================================
(deftest ^{:stratum 0} transition-basic-test
  (testing "transition moves to target state"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :a
                     :fsm/states {:a {:on {:next :b}}
                                  :b {:on {:next :c}}
                                  :c {:type :final}}})
          s0 (fsm/initialize machine)
          s1 (fsm/transition machine s0 :next)
          s2 (fsm/transition machine s1 :next)]
      (is (= :a (fsm/current-state s0)))
      (is (= :b (fsm/current-state s1)))
      (is (= :c (fsm/current-state s2))))))

(deftest ^{:stratum 0} transition-unknown-event-throws-test
  (testing "an event the state doesn't handle throws a typed anomaly — never a
            silent no-op (Fable review §2.2)"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/states {:idle {:on {:start :running}}
                                  :running {:type :final}}})
          s0 (fsm/initialize machine)
          ex (try (fsm/transition machine s0 :unknown-event) nil
                  (catch clojure.lang.ExceptionInfo e e))]
      (is (some? ex) "unknown event must throw, not return state unchanged")
      (is (= :anomalies/fsm-unknown-event (:anomaly/category (ex-data ex)))
          "typed category so boundaries can catch + emit :fsm/unknown-event")
      (is (= {:type :unknown-event} (:fsm/event (ex-data ex)))
          "ex-data names the offending event for diagnosis"))))

(deftest ^{:stratum 0} transition-result-unknown-event-returns-anomaly-test
  (testing "transition-result returns a canonical anomaly for unknown events"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/states {:idle {:on {:start :running}}
                                  :running {:type :final}}})
          s0 (fsm/initialize machine)
          result (fsm/transition-result machine s0 :unknown-event)]
      (is (anomaly/anomaly? result))
      (is (= :invalid-input (:anomaly/type result)))
      (is (= :anomalies/fsm-unknown-event (:anomaly/subtype result)))
      (is (= {:anomaly/category :anomalies/fsm-unknown-event
              :fsm/state s0
              :fsm/event {:type :unknown-event}}
             (:anomaly/data result)))
      (is (some? (:cause (meta result)))
          "preserves the clj-statecharts cause for the boundary wrapper"))))

(deftest ^{:stratum 0} transition-with-event-data-test
  (testing "transition accepts event with data"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/states {:idle {:on {:go :done}}
                                  :done {:type :final}}})
          s0 (fsm/initialize machine)
          s1 (fsm/transition machine s0 {:type :go :data {:reason "test"}})]
      (is (= :done (fsm/current-state s1))))))

;; ============================================================================
;; State query tests
;; ============================================================================
(deftest ^{:stratum 0} in-state?-test
  (testing "in-state? checks current state"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/states {:idle {:on {:start :running}}
                                  :running {:type :final}}})
          state (fsm/initialize machine)]
      (is (fsm/in-state? state :idle))
      (is (not (fsm/in-state? state :running))))))

(deftest ^{:stratum 0} final?-test
  (testing "final? detects final states"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :working
                     :fsm/states {:working {:on {:done :finished}}
                                  :finished {:type :final}}})
          s0 (fsm/initialize machine)
          s1 (fsm/transition machine s0 :done)]
      (is (not (fsm/final? machine s0)))
      (is (fsm/final? machine s1)))))

;; ============================================================================
;; Context tests
;; ============================================================================
(deftest ^{:stratum 0} context-test
  (testing "context returns context without internal state"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/context {:a 1 :b 2}
                     :fsm/states {:idle {:type :final}}})
          state (fsm/initialize machine)
          ctx (fsm/context state)]
      (is (= 1 (:a ctx)))
      (is (= 2 (:b ctx)))
      (is (not (contains? ctx :_state))))))

(deftest ^{:stratum 0} update-context-test
  (testing "update-context applies function to context"
    (let [machine (fsm/define-machine
                    {:fsm/id :test
                     :fsm/initial :idle
                     :fsm/context {:count 0}
                     :fsm/states {:idle {:type :final}}})
          s0 (fsm/initialize machine)
          s1 (fsm/update-context s0 update :count inc)]
      (is (= 0 (:count (fsm/context s0))))
      (is (= 1 (:count (fsm/context s1)))))))

;; ============================================================================
;; Guard tests
;; ============================================================================
(deftest ^{:stratum 0} guard-test
  (testing "guard creates predicate function"
    (let [g (fsm/guard (fn [ctx _event] (< (:attempts ctx) 3)))]
      (is (g {:attempts 0 :_state :x} {}))
      (is (g {:attempts 2 :_state :x} {}))
      (is (not (g {:attempts 3 :_state :x} {}))))))

(deftest ^{:stratum 0} all-guards-test
  (testing "all-guards combines with AND"
    (let [g1 (fsm/guard (fn [ctx _] (:a ctx)))
          g2 (fsm/guard (fn [ctx _] (:b ctx)))
          combined (fsm/all-guards g1 g2)]
      (is (combined {:a true :b true :_state :x} {}))
      (is (not (combined {:a true :b false :_state :x} {})))
      (is (not (combined {:a false :b true :_state :x} {}))))))

(deftest ^{:stratum 0} any-guard-test
  (testing "any-guard combines with OR"
    (let [g1 (fsm/guard (fn [ctx _] (:a ctx)))
          g2 (fsm/guard (fn [ctx _] (:b ctx)))
          combined (fsm/any-guard g1 g2)]
      (is (combined {:a true :b true :_state :x} {}))
      (is (combined {:a true :b false :_state :x} {}))
      (is (combined {:a false :b true :_state :x} {}))
      (is (not (combined {:a false :b false :_state :x} {}))))))

;; ============================================================================
;; Workflow FSM example test
;; ============================================================================
(deftest ^{:stratum 0} workflow-fsm-test
  (testing "workflow FSM handles typical workflow transitions"
    (let [machine (fsm/define-machine
                    {:fsm/id :workflow
                     :fsm/initial :idle
                     :fsm/context {:phase-index 0
                                   :phases [:plan :implement :verify]}
                     :fsm/states
                     {:idle      {:on {:start :running}}
                      :running   {:on {:phase-complete :running
                                       :workflow-complete :completed
                                       :fail :failed}}
                      :completed {:type :final}
                      :failed    {:type :final}}})
          s0 (fsm/initialize machine)
          s1 (fsm/transition machine s0 :start)
          s2 (fsm/transition machine s1 :phase-complete)
          s3 (fsm/transition machine s2 :workflow-complete)]
      (is (= :idle (fsm/current-state s0)))
      (is (= :running (fsm/current-state s1)))
      (is (= :running (fsm/current-state s2)))
      (is (= :completed (fsm/current-state s3)))
      (is (fsm/final? machine s3)))))
