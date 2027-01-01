;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-sender-interrupt-fixtures
  "Interrupt the waiter or throw on the real sender during authorization or submission."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authorization]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch :as launch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-settings :as settings]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as restoration]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-launch-fault-fixtures :as launch-fault]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]
            [clojure.test :refer [is]])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} operations
  [[trial/with-executable trial/execute-response :trial/provider]
   [restoration/with-input restoration/execute-response :restoration/provider]])

(defn- ^{:stratum 0} leave! [closed launch! permit! submit!]
  (try (launch! permit! submit!)
       (finally (deliver closed :closed))))

(defn- ^{:stratum 0} interrupt! [caller closed result operation & args]
  (let [;; Give a descheduled caller five seconds to withdraw and close the
        ;; handoff. Bound a stalled test only; do not wait for HTTP completion.
        caller-withdrawal-ms 5000
        value (apply operation args)]
    (when-not (identical? caller (Thread/currentThread))
      (.interrupt ^Thread caller)
      (deliver result (deref closed caller-withdrawal-ms :timeout)))
    value))

(defn- ^{:stratum 0} settled! [{:keys [host/runtime request] :as fixture} expected]
  (let [record (effect/read-record (:effects-directory runtime) (:effect/id request))
        issued (grant/current (:authority-directory runtime) (:effect/grant-id record))]
    (is (= expected (:effect/state record)))
    (is (= [:proposed :committing expected] (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (some? (:grant/revoked-at issued)))))

(def ^{:stratum 0} scenarios
  (concat [[:prepared :caller] [:submitted :caller]]
          (for [stage [:prepare :permit :start] fault [:direct :wrapped]] [stage fault])))

(defn- ^{:stratum 0} interrupt-sender! [invoke! stage fault]
  (let [interrupted (InterruptedException.)
        failure (case fault :direct interrupted :wrapped (java.io.IOException. interrupted))
        sender (atom nil)
        bindings (if (= :start stage)
                   {#'http/start! (partial launch-fault/fail-start! sender failure)}
                   {#'authorization/prepare-launch! (partial launch-fault/fail-authorization! stage sender failure)})
        result (with-redefs-fn bindings #(faults/capture-interruption! invoke!))]
    (is (and (some? @sender) (not (identical? @sender (Thread/currentThread)))))
    result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} interrupt-caller! [invoke! stage fixture]
  (let [closed (promise)
        result (promise)
        hook (case stage :prepared #'authorization/prepare-launch! :submitted #'http/start!)
        bindings {hook (partial interrupt! (Thread/currentThread) closed result @hook)
                  #'launch/start! (partial leave! closed launch/start!)}]
    (with-redefs-fn bindings
      (fn []
        (let [response (faults/capture-interruption! invoke!)]
          ;; A turn on the same sender drains the late return, including disposal.
          (is (= ::drained (attempt/recovery! (get-in fixture [:host/runtime :control])
                                              (constantly (constantly ::drained)))))
          (is (= :closed (when (realized? result) @result)))
          response)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check! [execute! provider [stage fault] fixture]
  (let [pending (CompletableFuture.)
        input (assoc-in fixture [:request provider :kubernetes/timeout-ms]
                        (:kubernetes/timeout-ms (settings/defaults!)))
        submitted? (= :submitted stage)
        invoke! (partial execute! input pending (constantly nil))
        expected (if (#{:start :submitted} stage) :unknown-outcome :failed)]
    (try
      (let [[[response calls] restored?] (if (= :caller fault)
                                           (interrupt-caller! invoke! stage input)
                                           (interrupt-sender! invoke! stage fault))]
        (is (true? restored?))
        (is (= (if submitted? 1 0) (count (trial/mutations calls))))
        (is (= submitted? (.isCancelled pending)))
        (is (= expected (get-in response [:anomaly/data :effect/transaction :effect/state])))
        (settled! fixture expected))
      (finally (.cancel pending true)))))

(comment ::only-provider-io-is-simulated)
