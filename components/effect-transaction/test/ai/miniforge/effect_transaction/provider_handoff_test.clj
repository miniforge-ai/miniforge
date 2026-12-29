;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.effect-transaction.provider-handoff-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.effect-transaction.provider-dispatch-fixtures :as fixture]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} protect! [steps launch!]
  (swap! steps conj :entered)
  (try
    (launch!)
    (is (nil? (launch!)))
    (finally (swap! steps conj :released))))

(defn- ^{:stratum 0} forbidden [& _] (throw (AssertionError.)))

(defn- ^{:stratum 0} record-observed-handle! [seen finish! owned]
  (swap! seen conj owned)
  (finish!))

(defn- ^{:stratum 0} record-launch! [steps handle]
  (swap! steps conj :started)
  handle)

(defn- ^{:stratum 0} confirm-owned-handle! [steps handle report started]
  (is (identical? handle started))
  (swap! steps conj :observed)
  report)

(defn- ^{:stratum 0} counted-launch! [calls]
  (swap! calls inc)
  (Object.))

(deftest ^{:stratum 0} test-interrupted-observation-keeps-a-launched-request-unresolved
  (let [interrupt! (fn [_] (throw (InterruptedException.)))]
    (try
      (let [result (effect/call-with-provider-handoff! fixture/dispatch! #(Object.) interrupt!)
            interrupted? (.isInterrupted (Thread/currentThread))]
        (is (= :unknown-outcome (:effect/outcome result)))
        (is interrupted?))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 0} test-invalid-handoff-input-refuses-before-any-callback
  (let [calls (atom 0)
        unexpected! (fn [& _] (swap! calls inc))
        diagnostics (fixture/provider-messages)
        arguments [unexpected! unexpected! unexpected! diagnostics]]
    (doseq [[position invalid] [[0 nil] [1 {}] [2 false] [3 nil] [3 {}]
                                [3 (dissoc diagnostics :dispatch/invalid-message)]
                                [3 (assoc diagnostics :dispatch/unconfirmed-message 42)]
                                [3 (assoc diagnostics :unexpected true)]]]
      (let [result (apply effect/call-with-provider-handoff! (assoc arguments position invalid))]
        (is (= :invalid-input (:anomaly/type result)))))
    (is (zero? @calls))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-unwound-admission-still-settles-its-owned-handle
  (let [handle (Object.)
        report (fixture/report :succeeded)
        seen (atom [])
        observe! (partial record-observed-handle! seen (constantly report))]
    (is (identical? report (effect/call-with-provider-handoff! fixture/after-result! (constantly handle) observe!)))
    (is (= [handle] @seen))))

(deftest ^{:stratum 1} test-unconfirmed-observation-preserves-diagnostics-and-never-retries
  (let [messages (fixture/provider-messages)]
    (doseq [finish! [(constantly nil) #(throw (IllegalStateException.))]]
      (let [handle (Object.)
            seen (atom [])
            observe! (partial record-observed-handle! seen finish!)
            result (effect/call-with-provider-handoff! fixture/dispatch! (constantly handle) observe! messages)]
        (is (= :unknown-outcome (:effect/outcome result)))
        (is (= (:dispatch/unconfirmed-message messages) (:effect/failure result)))
        (is (= [handle] @seen))))))

(deftest ^{:stratum 1} test-owned-launch-runs-once-and-observation-follows-admission-release
  (let [steps (atom [])
        handle (Object.)
        report (fixture/report :succeeded)
        start! (partial record-launch! steps handle)
        observe! (partial confirm-owned-handle! steps handle report)]
    (is (identical? report (effect/call-with-provider-handoff! (partial protect! steps) start! observe!)))
    (is (= [:entered :started :released :observed] @steps))))

(deftest ^{:stratum 1} test-refusal-and-lost-launch-have-different-outcomes
  (let [refused (fixture/refusal)]
    (is (identical? refused (effect/call-with-provider-handoff! (constantly refused) forbidden forbidden)))
    (is (= :failed (:effect/outcome (effect/call-with-provider-handoff! fixture/dispatch! (constantly nil) forbidden))))
    (is (= :unknown-outcome (:effect/outcome (effect/call-with-provider-handoff! fixture/dispatch! forbidden forbidden))))))

(deftest ^{:stratum 1} test-known-no-submission-uses-a-distinct-provider-diagnostic
  (let [{:dispatch/keys [unconfirmed-message invalid-message]} (fixture/provider-messages)
        not-submitted (:dispatch/unconfirmed-message (fixture/messages))
        diagnostic (effect/provider-dispatch-diagnostics unconfirmed-message invalid-message not-submitted)
        declined (effect/call-with-provider-handoff! fixture/dispatch! (constantly nil) forbidden diagnostic)
        lost (effect/call-with-provider-handoff! fixture/dispatch! forbidden forbidden diagnostic)]
    (is (= :failed (:effect/outcome declined)))
    (is (= not-submitted (:effect/failure declined)))
    (is (= :unknown-outcome (:effect/outcome lost)))
    (is (= unconfirmed-message (:effect/failure lost)))
    (is (= :invalid-input (:anomaly/type (effect/provider-dispatch-diagnostics
                                          unconfirmed-message invalid-message nil))))))

(deftest ^{:stratum 1} test-admission-cannot-substitute-a-handle-or-observe-a-foreign-callback
  (let [calls (atom 0)
        start! (partial counted-launch! calls)]
    (doseq [admit! [fixture/threaded! (constantly (fixture/report :succeeded))]]
      (is (= :failed (:effect/outcome (effect/call-with-provider-handoff! admit! start! forbidden)))))
    (is (zero? @calls))))

(comment (clojure.test/run-tests 'ai.miniforge.effect-transaction.provider-handoff-test))
