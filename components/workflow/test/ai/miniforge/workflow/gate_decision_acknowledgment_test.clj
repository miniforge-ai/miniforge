;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.gate-decision-acknowledgment-test
  "A gated phase advances only after its :gate/decision event is acknowledged."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.workflow.execution-transition :as transition]
            [ai.miniforge.workflow.gate-decision-test-support :as support]
            [ai.miniforge.workflow.phase-event-test-support :as journal]
            [clojure.test :refer [deftest is testing]])
  (:import (java.util.concurrent CountDownLatch)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} gated-step [gates ctx]
  (support/execute (support/interceptor gates) ctx false))

(defn- ^{:stratum 0} throwing [thrown & _args]
  (throw thrown))

(defn- ^{:stratum 0} step-and-flag
  "Run `step!` and return [its result, whether the thread was interrupted
   after it]. The flag is cleared even when `step!` throws, so it never
   reaches later tests; read it before any assertion, since clojure.test can
   consume a pending flag."
  [step!]
  (try [(step!) (Thread/interrupted)]
       (finally (Thread/interrupted))))

(defn- ^{:stratum 0} interrupt-on-decision!
  "A durable sink's write: when the event is the gate decision, it interrupts
   the thread and succeeds, as the file sink does with an interrupt that
   arrives before it takes the flag or after its last channel call."
  [event]
  (when (= :gate/decision (:event/type event))
    (.interrupt (Thread/currentThread))))

(defn- ^{:stratum 0} interrupt-and-fail-on-decision!
  "A durable sink's write: when the event is the gate decision, it interrupts
   the thread and fails, as the file sink does with an interrupt that arrives
   during its channel calls."
  [event]
  (when (= :gate/decision (:event/type event))
    (.interrupt (Thread/currentThread))
    (throw (ex-info "fixture write failed" {}))))

(defn- ^{:stratum 0} refusal-data
  "The anomaly data of a gated step's last execution error."
  [[result _calls]]
  (-> result :execution/errors last :anomaly :anomaly/data))

(defn- ^{:stratum 0} await-on-decision!
  "A subscriber that makes an interruptible blocking call on the gate
   decision: it awaits a latch that is already open. The call returns at
   once, unless the thread is interrupted; then it throws and clears the
   flag."
  [event]
  (when (= :gate/decision (:event/type event))
    (.await (CountDownLatch. 0))))

(defn- ^{:stratum 0} interrupt-then
  "Interrupt the thread, then run `step!`."
  [step!]
  (.interrupt (Thread/currentThread))
  (step!))

(defn- ^{:stratum 0} other-envelope [_stream event]
  (assoc event :envelope/id (random-uuid)))

(defn- ^{:stratum 0} enter-rejected [ctx]
  (assoc ctx :phase {:name :review :status :running :started-at 0
                     :result {:status :success :output {:review/decision :rejected}}}))

(defn- ^{:stratum 0} completing-leave
  "A :leave that recomputes :status from the agent result alone, as leave
   handlers did before they read the gate outcome."
  [ctx]
  (assoc-in ctx [:phase :status] :completed))

(defn- ^{:stratum 0} assert-refused [[result calls] scenario]
  (let [error (last (:execution/errors result))
        recorded (get-in result [:execution/phase-results :review])]
    (testing scenario
      (is (= :failed (:execution/status result)))
      (is (empty? calls) "neither the DAG handoff nor the machine transition ran")
      (is (= :gate-decision (:boundary error)))
      (is (= :review (:phase error)))
      (is (anomaly/any-anomaly? (:anomaly error)))
      (is (= :failed (:status recorded)) "recorded failed, so a resume re-runs the phase")
      (is (= support/output (get-in recorded [:result :output])) "phase output kept")
      (is (some #(= :gate/decision-unacknowledged (:code %)) (:phase/gate-errors recorded))))))

(deftest ^{:stratum 0} unacknowledged-plan-never-reaches-the-dag-executor
  (let [[result calls] (support/execute (support/interceptor [:review-approved])
                                        (support/context nil) true)]
    (is (empty? calls))
    (is (not (:dag/took-over result)))
    (is (= :gate-decision (:boundary (last (:execution/errors result)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-durable-advance [stream _options]
  (let [[result calls] (gated-step [:review-approved] (support/context stream))
        [decision] (support/decisions stream)]
    (is (= [:dag :transition] calls))
    (is (empty? (:execution/errors result)))
    (is (= :review (:gate/phase decision)))
    (is (= 0 (:event/sequence-number decision)))))

(defn- ^{:stratum 1} verify-pending-interrupt-refuses [stream _options]
  (let [step! (partial gated-step [:review-approved] (support/context stream))
        [step-result interrupted?] (step-and-flag (partial interrupt-then step!))]
    (is interrupted?)
    (is (empty? (support/decisions stream)) "nothing reaches the journal")
    (is (= :interrupted (:gate/publication-reason (refusal-data step-result))))
    (assert-refused step-result "pending interrupt on a current journal")))

(defn- ^{:stratum 1} verify-closed-journal-refuses [stream _options]
  (events/close-current-event-stream! stream)
  (assert-refused (gated-step [:review-approved] (support/context stream)) "closed current journal"))

(deftest ^{:stratum 1} acknowledged-decision-advances-and-is-published-for-its-phase
  (let [stream (support/legacy-stream)
        [result calls] (gated-step [:review-approved] (support/context stream))
        [decision] (support/decisions stream)]
    (is (= [:dag :transition] calls))
    (is (empty? (:execution/errors result)))
    (is (= :review (:gate/phase decision)) "phase name read from the phase map's :name")
    (is (nat-int? (:event/sequence-number decision)))
    (is (= (get-in result [:execution/phase-results :review :phase/decision-envelope])
           (:gate/decision-envelope decision)))))

(deftest ^{:stratum 1} interrupted-publication-refuses-and-restores-the-interrupt
  (let [[step-result interrupted?]
        (with-redefs [events/publish-persisted! (partial throwing (InterruptedException.))]
          (step-and-flag (partial gated-step [:review-approved] (support/context (support/legacy-stream)))))]
    (is interrupted?)
    (assert-refused step-result "interrupted publication")))

(deftest ^{:stratum 1} interrupt-during-publication-refuses
  (let [stream (events/create-event-stream {:sinks [(events/durable-sink interrupt-on-decision!)]})
        [step-result interrupted?] (step-and-flag (partial gated-step [:review-approved] (support/context stream)))]
    (is interrupted?)
    (is (= 1 (count (support/decisions stream))) "the decision was published and written")
    (is (= :interrupted (:gate/publication-reason (refusal-data step-result))))
    (assert-refused step-result "interrupt during publication")))

(deftest ^{:stratum 1} failed-write-on-an-interrupt-keeps-its-reason
  (let [stream (events/create-event-stream {:sinks [(events/durable-sink interrupt-and-fail-on-decision!)]})
        [step-result interrupted?] (step-and-flag (partial gated-step [:review-approved] (support/context stream)))]
    (is interrupted?)
    (is (nil? (:gate/publication-reason (refusal-data step-result))) "not the :interrupted refusal")
    (is (= :sink-write-failed (:publication/reason (refusal-data step-result))))
    (assert-refused step-result "failed write on an interrupted thread")))

(deftest ^{:stratum 1} interrupt-cleared-by-a-subscriber-still-refuses
  (let [stream (events/create-event-stream {:sinks [(events/durable-sink interrupt-on-decision!)]})
        _ (events/subscribe! stream :awaiter await-on-decision!)
        [step-result interrupted?] (step-and-flag (partial gated-step [:review-approved] (support/context stream)))]
    (is interrupted?)
    (is (= :interrupted (:gate/publication-reason (refusal-data step-result))))
    (assert-refused step-result "interrupt cleared by a subscriber")))

(deftest ^{:stratum 1} fatal-publication-error-propagates
  (with-redefs [events/publish-persisted! (partial throwing (AssertionError. "fatal"))]
    (is (thrown? AssertionError
                 (gated-step [:review-approved] (support/context (support/legacy-stream)))))))

(deftest ^{:stratum 1} ungated-phase-advances-without-a-stream
  (let [[result calls] (gated-step [] (support/context nil))]
    (is (= [:dag :transition] calls))
    (is (empty? (:execution/errors result)))
    (is (not (contains? (get-in result [:execution/phase-results :review])
                        :phase/decision-unacknowledged)))))

(deftest ^{:stratum 1} acknowledged-denial-is-never-recorded-as-success
  (let [denying {:config {:phase :review :gates [:review-approved]}
                 :enter enter-rejected :leave completing-leave}
        stream (support/legacy-stream)
        [result calls] (support/execute denying (support/context stream) false)
        recorded (get-in result [:execution/phase-results :review])]
    (is (= :deny (get-in recorded [:phase/decision-envelope :envelope/decision])))
    (is (= :failed (:status recorded)) "a :leave cannot turn a denied phase back to :completed")
    (is (= [:dag :transition] calls))
    (is (empty? (:execution/errors result)) "a denial is a phase failure, not a refusal")))

(deftest ^{:stratum 1} denied-enter-only-phase-cannot-advance
  (let [denying {:config {:phase :review :gates [:review-approved]} :enter enter-rejected}
        [result calls] (support/execute denying (support/context (support/legacy-stream)) false)
        recorded (get-in result [:execution/phase-results :review])]
    (is (= :deny (get-in recorded [:phase/decision-envelope :envelope/decision])))
    (is (= :failed (:status recorded)) "no :leave left it :running")
    (is (= :phase/fail (transition/determine-phase-event {} recorded)))
    (is (= [:dag :transition] calls))))

(deftest ^{:stratum 1} pending-interrupt-refuses-before-publication
  (let [stream (support/legacy-stream)
        step! (partial gated-step [:review-approved] (support/context stream))
        [step-result interrupted?] (step-and-flag (partial interrupt-then step!))]
    (is interrupted?)
    (is (empty? (support/decisions stream)) "the decision is not published")
    (is (= :interrupted (:gate/publication-reason (refusal-data step-result))))
    (assert-refused step-result "pending interrupt")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} pending-interrupt-refuses-before-a-current-journal
  (journal/with-stream verify-pending-interrupt-refuses))

(deftest ^{:stratum 2} durable-decision-advances-through-a-current-journal
  (journal/with-stream verify-durable-advance))

(deftest ^{:stratum 2} unacknowledged-decision-refuses-before-dag-and-transition
  (assert-refused (gated-step [:review-approved] (support/context nil)) "missing stream")
  (let [stream (support/legacy-stream)
        ctx (support/context stream)]
    (events/quiesce! stream {:workflow-id (:execution/id ctx)})
    (assert-refused (gated-step [:review-approved] ctx) "rejected receipt"))
  (journal/with-stream verify-closed-journal-refuses)
  (with-redefs [events/publish-persisted! (partial throwing (ex-info "sink offline" {}))]
    (assert-refused (gated-step [:review-approved] (support/context (support/legacy-stream)))
                    "publication exception"))
  (with-redefs [events/publish-persisted! (constantly (anomaly/anomaly :unavailable "refused" {}))]
    (assert-refused (gated-step [:review-approved] (support/context (support/legacy-stream)))
                    "anomaly receipt"))
  (with-redefs [events/publish-persisted! other-envelope]
    (assert-refused (gated-step [:review-approved] (support/context (support/legacy-stream)))
                    "mismatched receipt"))
  (with-redefs [gate/gates->envelope (constantly nil)]
    (assert-refused (gated-step [:review-approved] (support/context (support/legacy-stream)))
                    "no envelope minted"))
  (assert-refused (gated-step [:review-approved] (support/context (support/sinkless-legacy-stream)))
                  "legacy stream with no durable sink")
  (assert-refused (gated-step [:review-approved] (support/context (support/failing-legacy-stream)))
                  "durable sink failed to write the decision"))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.gate-decision-acknowledgment-test))
