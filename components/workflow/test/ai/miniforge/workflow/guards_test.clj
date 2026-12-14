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
(ns ai.miniforge.workflow.guards-test
  "Tests for the workflow named-guard registry and validator.

   This is the Phase 1 deliverable of the FSM RFC at
   `docs/architecture/workflow-fsm-guarded-transitions.md`. It exercises:

   1. The registry CRUD surface (register / lookup / unregister / clear).
   2. The reference walker against the three transition shapes
      clj-statecharts accepts (bare keyword, single map, ordered vector).
   3. The validator's two outcomes: nil on clean coverage, a structured
      error map on dangling references.
   4. End-to-end wiring through `validate-execution-machine` so a
      workflow with a dangling guard fails validation at compile time."
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.workflow.guards :as guards]
   [ai.miniforge.workflow.fsm :as workflow-fsm]))

;------------------------------------------------------------------------------ Fixture
;; Every test starts with an empty registry to keep cases independent.
(use-fixtures :each
  (fn [f]
    ;; Snapshot/restore so namespace-load-time registrations from
    ;; `standard-guards-and-actions` survive across tests that need a
    ;; clean slate. Clearing without restoration left :verdict/terminal?
    ;; / :budget/redirects-spent? unregistered for any test that ran
    ;; after this fixture.
    (let [snap (guards/snapshot-registry)]
      (guards/clear-registry!)
      (try (f) (finally (guards/restore-registry! snap))))))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Helpers
(defn- ^{:stratum 0} always-true [_state _event] true)

(defn- ^{:stratum 0} always-false [_state _event] false)

(deftest ^{:stratum 0} register-rejects-non-ifn-value-test
  (testing "register-guard! refuses non-IFn values with IllegalArgumentException
            — programmer-error guard per standards rule 005. Uses `ifn?` not
            `fn?` so multimethods, keywords-used-as-predicates, and sets
            are accepted (clj-statecharts accepts any callable)."
    (is (thrown? IllegalArgumentException
                 (guards/register-guard! :verdict/terminal? 42)))
    (is (thrown? IllegalArgumentException
                 (guards/register-guard! :verdict/terminal? "a string")))
    (is (thrown? IllegalArgumentException
                 (guards/register-guard! :verdict/terminal? nil)))))

(deftest ^{:stratum 0} register-accepts-non-fn-ifn-values-test
  (testing "register-guard! accepts callables that aren't fn? (keywords, sets,
            multimethods) because clj-statecharts dispatches on IFn — rejecting
            them at the registry would be tighter than the engine."
    ;; Keyword used as a predicate function (kw acts as (get m kw))
    (guards/register-guard! :verdict/kw-callable :some-keyword)
    (is (= :some-keyword (guards/lookup-guard :verdict/kw-callable)))
    ;; Set used as a predicate
    (guards/register-guard! :verdict/set-callable #{:a :b})
    (is (= #{:a :b} (guards/lookup-guard :verdict/set-callable)))))

;------------------------------------------------------------------------------ Reference walker
(deftest ^{:stratum 0} guard-references-empty-when-no-states-use-guards-test
  (testing "Phase 1 baseline: a state map with only bare-keyword transitions
            has zero guard references — the new code is no-op until phases
            opt in."
    (is (= [] (guards/guard-references {})))
    (is (= [] (guards/guard-references {:phase-0-review
                                        {:on {:phase/succeed :phase-1-implement
                                              :phase/fail :failed}}})))))

(deftest ^{:stratum 0} guard-references-extracts-from-single-map-test
  (testing "single-map transition with a :guard keyword is surfaced"
    (let [states {:phase-0-review
                  {:on {:phase/fail {:target :failed
                                     :guard :verdict/terminal?}}}}]
      (is (= [:verdict/terminal?] (guards/guard-references states))))))

(deftest ^{:stratum 0} guard-references-extracts-from-ordered-vector-test
  (testing "ordered guarded-array transition: every map-form :guard is
            surfaced, fall-through default (no :guard) is ignored"
    (let [states {:phase-0-review
                  {:on {:phase/fail
                        [{:target :failed   :guard :verdict/terminal?}
                         {:target :failed   :guard :budget/redirects-spent?}
                         {:target :implement :guard :config/on-fail-set?
                          :actions [:redirect/inc-count]}
                         {:target :failed}]}}}]
      (is (= [:budget/redirects-spent?
              :config/on-fail-set?
              :verdict/terminal?]
             (guards/guard-references states))
          "all three references; order is deterministic (sorted)"))))

(deftest ^{:stratum 0} guard-references-dedupes-across-states-test
  (testing "the same guard referenced from two states surfaces once"
    (let [states {:phase-0-review
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :failed}]}}
                  :phase-2-review-redux
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :failed}]}}}]
      (is (= [:verdict/terminal?] (guards/guard-references states))))))

(deftest ^{:stratum 0} guard-references-with-locations-test
  (testing "each reference carries its source state + event for actionable errors"
    (let [states {:phase-0-review
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :failed}]}}}
          refs   (guards/guard-references-with-locations states)]
      (is (= 1 (count refs)))
      (is (= {:state :phase-0-review
              :event :phase/fail
              :guard :verdict/terminal?}
             (first refs))))))

(deftest ^{:stratum 0} validate-returns-nil-when-no-guards-at-all-test
  (testing "no guards anywhere → validator returns nil (the Phase 1 baseline)"
    (let [states {:phase-0-plan {:on {:phase/succeed :phase-1-implement}}}]
      (is (nil? (guards/validate-guard-references states))))))

(deftest ^{:stratum 0} validate-flags-single-dangling-reference-test
  (testing "one unresolved :guard keyword → error with the offending ref"
    (let [states {:phase-0-review
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :failed}]}}}
          result (guards/validate-guard-references states)]
      (is (= :dangling-guard-references (:error result)))
      (is (= 1 (count (:references result))))
      (is (= {:state :phase-0-review
              :event :phase/fail
              :guard :verdict/terminal?}
             (first (:references result))))
      (is (string? (:message result))
          ":message is the localized error string"))))

(deftest ^{:stratum 0} validate-flags-multiple-dangling-references-test
  (testing "two unresolved refs → both surfaced in :references"
    (let [states {:phase-0-review
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :implement :guard :budget/available?}
                                     {:target :failed}]}}}
          result (guards/validate-guard-references states)]
      (is (= :dangling-guard-references (:error result)))
      (is (= #{:verdict/terminal? :budget/available?}
             (set (map :guard (:references result))))))))

;------------------------------------------------------------------------------ Integration through validate-execution-machine
;;
;; Production code does not yet ship workflows that reference guards by
;; keyword (Phase 1 lays foundation only). Construct a synthetic pipeline
;; here that DOES, to prove the end-to-end wiring catches dangling refs at
;; workflow validation time.
(deftest ^{:stratum 0} validate-execution-machine-passes-on-no-guards-test
  (testing "a workflow whose pipeline uses no guarded phases still
            validates cleanly — Phase 1 baseline. Post-Phase-3c the
            usual production phases (:review, :verify, :release,
            :implement) all reference standard guards by keyword; this
            test deliberately uses a NON-guarded-phase shape so it
            still exercises the 'no guard refs in the pipeline' path
            (the fixture wipes the registry for isolation, so any
            guarded phase would trip the dangling-ref check)."
    (let [workflow {:workflow/id :plain
                    :workflow/pipeline [{:phase :plan}
                                        {:phase :done}]}
          result (workflow-fsm/validate-execution-machine workflow)]
      (is (:valid? result))
      (is (empty? (:errors result))
          "no :dangling-guard-references entry when no guarded phase is in the pipeline"))))

(deftest ^{:stratum 0} resolve-throws-on-unregistered-keyword-test
  (testing "an unregistered keyword that survived validation throws
            IllegalStateException at resolve time — programmer-error
            guard per rule 005, because the validator should have caught
            it before this step"
    (let [states {:s {:on {:e [{:target :a :guard :not/registered}]}}}]
      (is (thrown? IllegalStateException
                   (guards/resolve-guard-keywords states))))))

(deftest ^{:stratum 0} resolve-handles-bare-keyword-transitions-test
  (testing "transition that is just a keyword (target state-id, no guard)
            passes through resolution unchanged"
    (let [states {:s {:on {:e :other-state}}}]
      (is (= states (guards/resolve-guard-keywords states))))))

;------------------------------------------------------------------------------ Layer 1

;------------------------------------------------------------------------------ Registry
(deftest ^{:stratum 1} register-and-lookup-test
  (testing "register-guard! makes the predicate retrievable by keyword"
    (guards/register-guard! :budget/redirects-available? always-true)
    (is (= always-true (guards/lookup-guard :budget/redirects-available?))
        "lookup returns the exact registered fn")
    (is (contains? (guards/registered-keys) :budget/redirects-available?)
        "registered-keys includes the new entry")))

(deftest ^{:stratum 1} unregister-test
  (testing "unregister-guard! removes a previously-registered entry"
    (guards/register-guard! :verdict/terminal? always-true)
    (guards/unregister-guard! :verdict/terminal?)
    (is (nil? (guards/lookup-guard :verdict/terminal?))
        "lookup returns nil after unregister")
    (is (not (contains? (guards/registered-keys) :verdict/terminal?))
        "registered-keys no longer includes it")))

(deftest ^{:stratum 1} register-rejects-non-keyword-test
  (testing "register-guard! refuses non-keyword keys with IllegalArgumentException
            — programmer-error guard per standards rule 005"
    (is (thrown? IllegalArgumentException
                 (guards/register-guard! "verdict/terminal?" always-true)))
    (is (thrown? IllegalArgumentException
                 (guards/register-guard! nil always-true)))))

;------------------------------------------------------------------------------ Validator
(deftest ^{:stratum 1} validate-returns-nil-for-clean-coverage-test
  (testing "every :guard reference resolves → validator returns nil"
    (guards/register-guard! :verdict/terminal? always-true)
    (let [states {:phase-0-review
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :failed}]}}}]
      (is (nil? (guards/validate-guard-references states))))))

(deftest ^{:stratum 1} validate-distinguishes-registered-from-dangling-test
  (testing "one ref registered + one dangling → only the dangling one is flagged"
    (guards/register-guard! :verdict/terminal? always-true)
    (let [states {:phase-0-review
                  {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                     {:target :implement :guard :budget/available?}
                                     {:target :failed}]}}}
          result (guards/validate-guard-references states)]
      (is (= 1 (count (:references result))))
      (is (= :budget/available? (:guard (first (:references result))))))))

;------------------------------------------------------------------------------ Resolver (Phase 2a)
;;
;; Resolution substitutes keyword-form `:guard` references with the
;; registered fn at machine-compile time. Lives alongside the validator
;; so a single registry round-trip is testable end-to-end.
(deftest ^{:stratum 1} resolve-substitutes-registered-fns-test
  (testing "resolve-guard-keywords replaces keyword refs with fns"
    (guards/register-guard! :verdict/terminal? always-true)
    (let [states  {:phase-0-review
                   {:on {:phase/fail [{:target :failed :guard :verdict/terminal?}
                                      {:target :failed}]}}}
          resolved (guards/resolve-guard-keywords states)
          entry    (-> resolved :phase-0-review :on :phase/fail first)]
      (is (= always-true (:guard entry))
          "keyword replaced by the registered fn"))))

(deftest ^{:stratum 1} resolve-leaves-non-keyword-guards-untouched-test
  (testing "guards that are already fns pass through resolution"
    (let [states  {:s {:on {:e [{:target :a :guard always-true}]}}}
          resolved (guards/resolve-guard-keywords states)
          entry    (-> resolved :s :on :e first)]
      (is (= always-true (:guard entry))))))
