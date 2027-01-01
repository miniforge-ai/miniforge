;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-replica-trial-admission-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.messages :as msg]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} after-disposition! [state record! action! & args]
  (let [record (apply record! args)]
    (when (= state (:effect/state record)) (action!))
    record))

(defn- ^{:stratum 0} fail-when-armed! [armed? failure operation & args]
  (if @armed? (throw+ failure) (apply operation args)))

(defn- ^{:stratum 0} retained-record [{:keys [host/runtime request]}]
  (effect/read-record (:effects-directory runtime) (:effect/id request)))

(defn- ^{:stratum 0} assert-no-submission! [message-key record calls]
  (is (= :failed (:effect/state record)))
  (is (= (msg/ts message-key) (:effect/failure record)))
  (is (empty? (trial/mutations calls))))

(defn- ^{:stratum 0} expire-request! [prepare prepared? settings record]
  (let [prepared (prepare settings record)]
    (reset! prepared? true)
    (assoc prepared ::http/until (io/deadline 0))))

(defn- ^{:stratum 0} fail-preparation! [reached? _settings _record]
  (reset! reached? true)
  (throw (IllegalArgumentException.)))

(defn- ^{:stratum 0} change-during-preparation! [prepare change scenario reached? settings record]
  (let [prepared (prepare settings record)
        report (trial/change! change scenario)]
    (when (= :stop change) (is (false? (:effects-settled? report))))
    (when (#{:stop :revoke} change) (is (some? (:grant/revoked-at (trial/current-grant scenario)))))
    (reset! reached? true)
    prepared))

(defn- ^{:stratum 0} arm-read! [prepare armed reached? settings record]
  (let [request (prepare settings record)]
    (reset! armed reached?)
    request))

(defn- ^{:stratum 0} change-on-read! [armed change scenario current & args]
  (when-let [reached? (first (reset-vals! armed nil))]
    (trial/change! change scenario)
    (reset! reached? true))
  (apply current args))

(defn- ^{:stratum 0} capture-fatal! [invoke!]
  (try+ (invoke!) nil (catch Error error error)))

(defn- ^{:stratum 0} interrupt! [& _] (throw (InterruptedException.)))

(defn- ^{:stratum 0} stop-after-allow! [armed? scenario authorize! & args]
  (let [result (apply authorize! args)]
    (when (and (grant/authorized? result) (compare-and-set! armed? true false))
      (trial/change! :stop scenario))
    result))

(defn- ^{:stratum 0} stop-before-success-audit! [record! report scenario ctx directory effect-id decision]
  (let [record (effect/read-record directory effect-id)]
    (when (= :succeeded (:effect/state record))
      (reset! report (trial/change! :stop scenario)))
    (record! ctx directory effect-id decision)))

(deftest ^{:stratum 0} escaping-interruption-leaves-the-test-runner-clear
  (let [failure (InterruptedException.)
        invoke! #(do (.interrupt (Thread/currentThread)) (throw failure))]
    (try
      (is (identical? failure (try (faults/capture-interruption! invoke!)
                                   (catch InterruptedException thrown thrown))))
      (is (not (.isInterrupted (Thread/currentThread))))
      (finally (Thread/interrupted)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-interruption! [stage expected patches scenario]
  (let [starts (atom 0)
        start! http/start!
        attempt! (fn [prepared]
                   (swap! starts inc)
                   (if (= :start stage) (interrupt!) (start! prepared)))
        [[result calls] restored?]
        (with-redefs [http/start! attempt!
                      http/prepare (if (= :prepare stage) interrupt! http/prepare)
                      http/observe! (if (= :observe stage) interrupt! http/observe!)]
          (faults/capture-interruption! (partial trial/execute scenario)))
        record (retained-record scenario)]
    (is restored?)
    (is (= (if (= :prepare stage) 0 1) @starts))
    (is (= patches (count (trial/mutations calls))))
    (is (= expected (:effect/state record)))
    (is (= record (get-in result [:anomaly/data :effect/transaction])))
    (is (= [:proposed :committing expected] (mapv :opsv/effect-state (forward/dispositions scenario))))
    (is (some? (:grant/revoked-at (trial/current-grant scenario))))))

(defn- ^{:stratum 1} check-preparation-refusal! [prepare scenario]
  (let [reached? (atom false)]
    (with-redefs [http/prepare (partial prepare reached?)]
      (let [[result calls] (trial/execute scenario)
            record (retained-record scenario)]
        (is (true? @reached?))
        (is (= (msg/ts :experiment/native-start-failed) (:anomaly/message result)))
        (is (= record (get-in result [:anomaly/data :effect/transaction])))
        (assert-no-submission! :replicas/submission-refused record calls)))))

(defn- ^{:stratum 1} check-transport-failure! [stage failure scenario]
  (let [starts (atom 0)
        fatal? (instance? Error failure)
        fail! (fn [_] (swap! starts inc) (throw+ failure))
        response (java.util.concurrent.CompletableFuture/failedFuture failure)]
    (with-redefs [http/start! (if (= :start stage) fail! http/start!)]
      (let [[result sent] (trial/with-pending-response scenario response (if fatal? capture-fatal! #(%)))
            record (retained-record scenario)
            audit (mapv :opsv/effect-state (forward/dispositions scenario))
            grant (trial/current-grant scenario)
            [retry calls] (trial/execute scenario)]
        (is (= :unknown-outcome (:effect/state record)))
        (is (= [:proposed :committing :unknown-outcome] audit))
        (is (some? (:grant/revoked-at grant)))
        (if fatal?
          (is (identical? failure result))
          (do (is (= :unavailable (:anomaly/type result)))
              (is (= (msg/ts :experiment/native-start-uncertain) (:anomaly/message result)))
              (is (= record (get-in result [:anomaly/data :effect/transaction])))))
        (is (= (msg/ts :replicas/unconfirmed) (:effect/failure record)))
        (is (= :conflict (:anomaly/type retry)))
        (is (= record (retained-record scenario)))
        (is (empty? (trial/mutations calls)))
        (is (= (if (= :start stage) [1 0] [0 1]) [@starts (count (trial/mutations sent))]))))))

(defn- ^{:stratum 1} check-fatal-admission! [stage {:keys [host/runtime] :as scenario}]
  (let [failure (AssertionError.)
        states (cond-> [:proposed :committing] (= :preparation stage) (conj :failed))
        armed? (atom false)
        arm! #(if (= :audit stage) (throw+ failure) (reset! armed? true))
        [caught calls] (with-redefs [audit/record! (partial after-disposition! :committing audit/record! arm!)
                                     grant/current (if (= :authority stage)
                                                     (partial fail-when-armed! armed? failure grant/current)
                                                     grant/current)
                                     http/prepare (if (= :preparation stage) (fn [_ _] (throw+ failure)) http/prepare)]
                         (trial/with-pending-response scenario nil capture-fatal!))]
    (is (identical? failure caught))
    (is (empty? (trial/mutations calls)))
    (is (= (peek states) (:effect/state (retained-record scenario))))
    (is (= states (mapv :opsv/effect-state (forward/dispositions scenario))))
    (is (zero? (:in-flight (actuation/mutation-status (:fence runtime)))))
    (is (some? (:grant/revoked-at (trial/current-grant scenario))))))

(defn- ^{:stratum 1} check-stop-after-grant! [scenario]
  (let [armed? (atom false)]
    (with-redefs [audit/record! (partial after-disposition! :committing audit/record! #(reset! armed? true))
                  grant/authorize (partial stop-after-allow! armed? scenario grant/authorize)]
      (let [[_ calls] (trial/execute scenario)]
        (is (false? @armed?))
        (assert-no-submission! :experiment/native-start-refused (retained-record scenario) calls)))))

(defn- ^{:stratum 1} check-stop-before-final-audit! [scenario]
  (let [report (atom nil)]
    (with-redefs [audit/record! (partial stop-before-success-audit! audit/record! report scenario)]
      (let [[result calls] (trial/execute scenario)]
        (is (= :succeeded (:effect/state result)))
        (is (false? (:effects-settled? @report)))
        (is (= 1 (count (trial/mutations calls))))
        (is (true? (:effects-settled? (trial/change! :stop scenario))))))))

(defn- ^{:stratum 1} check-fatal-clock! [{:keys [host/runtime] :as scenario}]
  (let [armed? (atom false)
        failure (AssertionError.)
        clock (partial fail-when-armed! armed? failure (:clock runtime))]
    (with-redefs [audit/record! (partial after-disposition! :proposed audit/record! #(reset! armed? true))]
      (let [caught (capture-fatal! #(trial/execute (assoc-in scenario [:host/runtime :clock] clock)))
            status (actuation/mutation-status (:fence runtime))]
        (is (identical? failure caught))
        (is (true? (:stopped? status)))
        (is (zero? (:in-flight status)))
        (is (some? (:grant/revoked-at (trial/current-grant scenario))))))))

(defn- ^{:stratum 1} check-closed-authority! [failure message-key scenario]
  (let [armed? (atom false)]
    (with-redefs [audit/record! (partial after-disposition! :committing audit/record! #(reset! armed? true))
                  grant/current (partial fail-when-armed! armed? failure grant/current)]
      (let [[_ calls] (trial/execute scenario)]
        (assert-no-submission! message-key (retained-record scenario) calls)))))

(defn- ^{:stratum 1} check-readiness-arity! [{:keys [host/runtime] :as scenario}]
  (let [armed? (atom false)
        failure (clojure.lang.ArityException. 0 (str (:current-context runtime)))
        read-context! (partial fail-when-armed! armed? failure (:current-context runtime))
        instrumented (assoc-in scenario [:host/runtime :current-context] read-context!)]
    (with-redefs [audit/record! (partial after-disposition! :committing audit/record! #(reset! armed? true))]
      (let [[_ calls] (trial/execute instrumented)]
        (assert-no-submission! :experiment/native-start-refused (retained-record scenario) calls)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} interrupted-handoff-restores-signal-after-final-audit-and-revocation
  (doseq [[stage expected patches] [[:prepare :failed 0] [:start :unknown-outcome 0] [:observe :unknown-outcome 1]]]
    (trial/with-executable (partial check-interruption! stage expected patches))))

(deftest ^{:stratum 2} deadline-expiring-inside-admitted-launch-refuses-without-patching
  (trial/with-executable (partial check-preparation-refusal! (partial expire-request! http/prepare))))

(deftest ^{:stratum 2} preparation-exception-is-not-an-unknown-submission
  (trial/with-executable (partial check-preparation-refusal! fail-preparation!)))

(deftest ^{:stratum 2} loss-of-authority-during-request-preparation-prevents-transport-start
  (doseq [change [:stop :expiry :revoke :policy]]
    (trial/with-executable #(check-preparation-refusal! (partial change-during-preparation! http/prepare change %) %))))

(deftest ^{:stratum 2} authority-loss-during-final-host-reads-refuses-submission
  (doseq [[field change] [[:current-context :expiry] [:clock :revoke]]]
    (trial/with-executable
      (fn [scenario]
        (let [armed (atom nil)
              instrumented (update-in scenario [:host/runtime field] #(partial change-on-read! armed change scenario %))]
          (check-preparation-refusal! (partial arm-read! http/prepare armed) instrumented))))))

(deftest ^{:stratum 2} test-transport-failure-retains-uncertainty-and-prevents-replay
  (doseq [stage [:start :observe] failure [(java.io.IOException.) (AssertionError.)]]
    (trial/with-executable (partial check-transport-failure! stage failure))))

(deftest ^{:stratum 2} fatal-admission-rethrows-the-original-error-without-patching
  (doseq [stage [:audit :authority :preparation]]
    (trial/with-executable (partial check-fatal-admission! stage))))

(deftest ^{:stratum 2} stop-after-current-grant-allows-still-prevents-the-patch
  (trial/with-executable check-stop-after-grant!))

(deftest ^{:stratum 2} stop-before-final-audit-still-sees-an-active-replica-effect
  (trial/with-executable check-stop-before-final-audit!))

(deftest ^{:stratum 2} fatal-replica-commit-clock-error-releases-the-slot-and-rethrows
  (trial/with-executable check-fatal-clock!))

(deftest ^{:stratum 2} authority-exception-before-launch-is-not-a-reconciliation-request
  (doseq [[failure message-key] [[(IllegalStateException.) :replicas/submission-refused]
                                 [(clojure.lang.ArityException. 0 (str #'grant/current)) :experiment/native-start-refused]]]
    (trial/with-executable (partial check-closed-authority! failure message-key))))

(deftest ^{:stratum 2} malformed-commit-time-readiness-refuses-before-submission
  (trial/with-executable check-readiness-arity!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-replica-trial-admission-integration-test))
