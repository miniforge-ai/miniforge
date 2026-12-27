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
(ns ai.miniforge.gate.interface-test
  "Tests for the gate component."
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.schema.interface :as schema]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.event-stream.interface :as es]
   ;; Require implementations to register methods
   [ai.miniforge.gate.syntax]
   [ai.miniforge.gate.lint]
   [ai.miniforge.gate.test]
   [ai.miniforge.gate.policy]
   [ai.miniforge.gate.registry :as registry]))

(use-fixtures :once (schema/instrument-fixture 'ai.miniforge.gate.interface))

;------------------------------------------------------------------------------ Layer 0

(defmethod ^{:stratum 0} registry/get-gate ::response-shaped
  [_]
  {:name        ::response-shaped
   :description "Passes in the canonical response/success shape"
   :check       (fn [_artifact _ctx] (response/success {}))
   :repair      nil})

;; ============================================================================
;; Registry tests
;; ============================================================================
(deftest ^{:stratum 0} get-gate-syntax-test
  (testing "get-gate returns gate for :syntax"
    (let [g (gate/get-gate :syntax)]
      (is (map? g))
      (is (= :syntax (:name g)))
      (is (fn? (:check g))))))

(deftest ^{:stratum 0} get-gate-lint-test
  (testing "get-gate returns gate for :lint"
    (let [g (gate/get-gate :lint)]
      (is (map? g))
      (is (= :lint (:name g)))
      (is (fn? (:check g))))))

(deftest ^{:stratum 0} get-gate-tests-pass-test
  (testing "get-gate returns gate for :tests-pass"
    (let [g (gate/get-gate :tests-pass)]
      (is (map? g))
      (is (= :tests-pass (:name g)))
      (is (fn? (:check g))))))

(deftest ^{:stratum 0} get-gate-coverage-test
  (testing "get-gate returns gate for :coverage"
    (let [g (gate/get-gate :coverage)]
      (is (map? g))
      (is (= :coverage (:name g)))
      (is (fn? (:check g))))))

(deftest ^{:stratum 0} get-gate-no-secrets-test
  (testing "get-gate returns gate for :no-secrets"
    (let [g (gate/get-gate :no-secrets)]
      (is (map? g))
      (is (= :no-secrets (:name g)))
      (is (fn? (:check g))))))

(deftest ^{:stratum 0} get-gate-plan-complete-test
  (testing "get-gate returns gate for :plan-complete"
    (let [g (gate/get-gate :plan-complete)]
      (is (map? g))
      (is (= :plan-complete (:name g)))
      (is (fn? (:check g))))))

(deftest ^{:stratum 0} get-gate-unknown-test
  (testing "get-gate returns a fail-closed default for an unknown gate"
    (let [g (gate/get-gate :unknown-gate)]
      (is (map? g))
      (is (= :unknown-gate (:name g)))
      (is (fn? (:check g)))
      ;; Unknown gate must fail closed, not pass through.
      (let [result ((:check g) {} {})]
        (is (false? (:passed? result)))
        (is (= :unknown-gate (-> result :errors first :type)))))))

;; ============================================================================
;; Gate check tests
;; ============================================================================
(deftest ^{:stratum 0} check-gate-syntax-valid-test
  (testing "syntax gate passes for valid Clojure"
    (let [result (gate/check-gate :syntax {:content "(+ 1 2)"} {})]
      (is (:passed? result)))))

(deftest ^{:stratum 0} check-gate-syntax-invalid-test
  (testing "syntax gate fails for invalid Clojure"
    (let [result (gate/check-gate :syntax {:content "(+ 1 2"} {})]
      (is (not (:passed? result)))
      (is (seq (:errors result))))))

(deftest ^{:stratum 0} check-gate-no-secrets-clean-test
  (testing "no-secrets gate passes for clean content"
    (let [result (gate/check-gate :no-secrets {:content "(def x 42)"} {})]
      (is (:passed? result)))))

(deftest ^{:stratum 0} check-gate-no-secrets-detected-test
  (testing "no-secrets gate fails when secrets detected"
    ;; Pattern expects: password = "value" format
    (let [result (gate/check-gate :no-secrets
                                   {:content "password = \"mysecretpassword123\""}
                                   {})]
      (is (not (:passed? result))))))

(deftest ^{:stratum 0} check-gate-plan-complete-valid-test
  (testing "plan-complete gate passes for complete plan"
    (let [result (gate/check-gate :plan-complete
                                   {:plan {:steps [{:name "step1"}]}}
                                   {})]
      (is (:passed? result)))))

(deftest ^{:stratum 0} check-gate-plan-complete-empty-test
  (testing "plan-complete gate fails for empty plan"
    (let [result (gate/check-gate :plan-complete
                                   {:plan {:steps []}}
                                   {})]
      (is (not (:passed? result))))))

;; ============================================================================
;; Check gates (multiple) tests
;; ============================================================================
(deftest ^{:stratum 0} check-gates-all-pass-test
  (testing "check-gates returns passed when all gates pass"
    (let [result (gate/check-gates [:syntax]
                                    {:content "(+ 1 2)"}
                                    {})]
      (is (:passed? result))
      (is (empty? (:failed-gates result))))))

(deftest ^{:stratum 0} check-gates-one-fails-test
  (testing "check-gates returns failed when any gate fails"
    ;; Pattern expects: password = "value" format
    (let [result (gate/check-gates [:syntax :no-secrets]
                                    {:content "password = \"secretpassword123\""}
                                    {})]
      ;; Syntax passes but secrets fails
      (is (not (:passed? result)))
      (is (seq (:failed-gates result))))))

(deftest ^{:stratum 0} check-gates-empty-test
  (testing "check-gates passes for empty gate list"
    (let [result (gate/check-gates [] {} {})]
      (is (:passed? result)))))

(deftest ^{:stratum 0} check-gates-response-shaped-gate-test
  (testing "check-gates correctly handles gates that return response/success shape"
    ;; Before the fix, (every? :passed? results) saw nil for response-shaped results
    ;; and declared overall :passed? false despite the gate passing.
    (let [artifact {:code/files [{:path "src/foo.clj" :content "(+ 1 2)" :action :create}]}
          result   (gate/check-gates [::response-shaped] artifact {})]
      (is (true? (:passed? result))
          "check-gates must return :passed? true when gate passes via response/success shape")
      (is (empty? (:failed-gates result))
          "failed-gates must be empty when gate passes"))))

;; ============================================================================
;; Repair gate tests
;; ============================================================================
(deftest ^{:stratum 0} repair-gate-no-repair-test
  (testing "repair-gate returns failure when gate has no repair function"
    (let [result (gate/repair-gate :no-secrets {:content "bad"} [] {})]
      (is (not (:success? result)))
      (is (= :no-secrets (:gate result))))))

;; ============================================================================
;; Response chain tests
;; ============================================================================
(deftest ^{:stratum 0} check-gates-chain-all-pass-test
  (testing "check-gates-chain succeeds when all gates pass"
    (let [chain (gate/check-gates-chain [:syntax]
                                         {:content "(+ 1 2)"}
                                         {})]
      (is (response/succeeded? chain))
      (is (= [:syntax] (response/operations chain))))))

(deftest ^{:stratum 0} check-gates-chain-one-fails-test
  (testing "check-gates-chain fails when any gate fails"
    (let [chain (gate/check-gates-chain [:syntax :no-secrets]
                                         {:content "password = \"secretpassword123\""}
                                         {})]
      ;; Syntax passes but secrets fails
      (is (response/failed? chain))
      (is (= :no-secrets (:operation (response/first-failure chain))))
      (is (= :anomalies.gate/validation-failed
             (:anomaly (response/first-failure chain)))))))

(deftest ^{:stratum 0} check-gates-chain-empty-test
  (testing "check-gates-chain succeeds for empty gate list"
    (let [chain (gate/check-gates-chain [] {} {})]
      (is (response/succeeded? chain))
      (is (empty? (response/operations chain))))))

;; ============================================================================
;; Event emission wiring tests
;; ============================================================================
(deftest ^{:stratum 0} check-gate-emits-events-on-pass-test
  (testing "check-gate emits gate/started and gate/passed when gate passes"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)
          ctx {:event-stream stream :workflow/id wf-id}
          _result (gate/check-gate :syntax {:content "(+ 1 2)"} ctx)
          events (es/get-events stream)]
      (is (some #(= :gate/started (:event/type %)) events))
      (is (some #(= :gate/passed (:event/type %)) events))
      (is (not (some #(= :gate/failed (:event/type %)) events))))))

(deftest ^{:stratum 0} check-gate-emits-events-on-fail-test
  (testing "check-gate emits gate/started and gate/failed when gate fails"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)
          ctx {:event-stream stream :workflow/id wf-id}
          _result (gate/check-gate :syntax {:content "(+ 1 2"} ctx)
          events (es/get-events stream)]
      (is (some #(= :gate/started (:event/type %)) events))
      (is (some #(= :gate/failed (:event/type %)) events))
      (is (not (some #(= :gate/passed (:event/type %)) events))))))

(deftest ^{:stratum 0} check-gate-events-name-the-execution-test
  (testing "given a workflow context (:execution/id, no :workflow/id) → each gate event names the run"
    (let [stream (es/create-event-stream {:sinks []})
          run-id (random-uuid)
          _result (gate/check-gate :syntax {:content "(+ 1 2"}
                                   {:event-stream stream :execution/id run-id})
          events (filter #(#{:gate/started :gate/failed} (:event/type %))
                         (es/get-events stream))]
      (is (= #{:gate/started :gate/failed} (set (map :event/type events))))
      (is (every? #(= run-id (:workflow/id %)) events)))))

(deftest ^{:stratum 0} check-gate-works-without-event-stream-test
  (testing "check-gate still works when no event-stream in context"
    (let [result (gate/check-gate :syntax {:content "(+ 1 2)"} {})]
      (is (:passed? result))
      (is (= :syntax (:gate result))))))

;; ============================================================================
;; Review-approved gate tests (PR #288)
;; ============================================================================
(deftest ^{:stratum 0} check-gate-review-approved-via-decision-test
  (testing "review-approved gate passes when :review/decision is :approved"
    (let [result (gate/check-gate :review-approved
                                   {:review/decision :approved}
                                   {})]
      (is (:passed? result))))

  (testing "review-approved gate passes when :review/decision is :conditionally-approved"
    (let [result (gate/check-gate :review-approved
                                   {:review/decision :conditionally-approved}
                                   {})]
      (is (:passed? result))))

  (testing "review-approved gate fails when :review/decision is :rejected"
    (let [result (gate/check-gate :review-approved
                                   {:review/decision :rejected}
                                   {})]
      (is (not (:passed? result)))
      (is (= :not-approved (get-in (first (:errors result)) [:type])))))

  (testing "explicit negative review decisions override legacy fallback approval flags"
    (let [result (gate/check-gate :review-approved
                                  {:review/decision :changes-requested
                                   :metadata {:approved true}
                                   :review {:approved true}}
                                  {})]
      (is (not (:passed? result)))
      (is (= :not-approved (get-in (first (:errors result)) [:type]))))))

(deftest ^{:stratum 0} check-gate-review-approved-canonical-only-test
  (testing "review-approved gate keys ONLY off the canonical :review/decision —
            legacy metadata-flag shapes no longer approve (they were fossils
            from before the verdict keyword and could approve an artifact with
            no real verdict)."
    (is (not (:passed? (gate/check-gate :review-approved {:metadata {:approved true}} {}))))
    (is (not (:passed? (gate/check-gate :review-approved {:artifact/metadata {:approved true}} {}))))
    (is (not (:passed? (gate/check-gate :review-approved {:review {:approved true}} {})))))

  (testing "passes on the canonical :review/decision :approved"
    (is (:passed? (gate/check-gate :review-approved {:review/decision :approved} {}))))

  (testing "review-approved gate fails when no approval signal present"
    (let [result (gate/check-gate :review-approved {} {})]
      (is (not (:passed? result))))))
