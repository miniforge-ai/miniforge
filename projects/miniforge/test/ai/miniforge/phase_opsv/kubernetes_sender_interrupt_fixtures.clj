;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-sender-interrupt-fixtures
  "Interrupt the real waiter or throw from the sender during transport submission."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authorization]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch :as launch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-settings :as settings]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as restoration]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]
            [clojure.test :refer [is]]
            [slingshot.slingshot :refer [throw+]])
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

(defn- ^{:stratum 0} interrupt-sender! [invoke! stage]
  (let [interrupted (InterruptedException.)
        failure (case stage :direct interrupted :wrapped (java.io.IOException. interrupted))]
    (with-redefs [http/start! (fn [_] (throw+ failure))]
      (faults/capture-interruption! invoke!))))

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

(defn ^{:stratum 2} check! [execute! provider stage fixture]
  (let [pending (CompletableFuture.)
        input (assoc-in fixture [:request provider :kubernetes/timeout-ms]
                        (:kubernetes/timeout-ms (settings/defaults!)))
        submitted? (= :submitted stage)
        invoke! (partial execute! input pending (constantly nil))
        expected (if (= :prepared stage) :failed :unknown-outcome)]
    (try
      (let [[[response calls] restored?] (if (#{:direct :wrapped} stage)
                                           (interrupt-sender! invoke! stage)
                                           (interrupt-caller! invoke! stage input))]
        (is (true? restored?))
        (is (= (if submitted? 1 0) (count (trial/mutations calls))))
        (is (= submitted? (.isCancelled pending)))
        (is (= expected (get-in response [:anomaly/data :effect/transaction :effect/state])))
        (settled! fixture expected))
      (finally (.cancel pending true)))))

(comment ::only-provider-io-is-simulated)
