;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-provider-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-provider :as provider]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-permit-release-fixtures :as permit]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-execution-fixtures :as creation]
            [ai.miniforge.phase-opsv.messages :as msg]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare-and-change! [prepare change! reached? settings record]
  (let [prepared (prepare settings record)]
    (change!)
    (reset! reached? true)
    prepared))

(defn- ^{:stratum 0} lose-authority! [change {:keys [host/supervisor host/clock] :as fixture}]
  (case change
    :stop (is (false? (:effects-settled? (phase/stop-supervised-runs! supervisor @clock))))
    :policy (forward/deny-policy! fixture)
    :expiry (swap! clock #(.plusSeconds % creation/beyond-grant-lifetime-seconds))
    :revoke (is (some? (:grant/revoked-at (creation/revoke-current-grant! fixture))))))

(defn- ^{:stratum 0} interrupt! [& _] (throw (InterruptedException.)))

(defn- ^{:stratum 0} final-read! [{:keys [host/clock] :as fixture}]
  (let [reads (atom 0)
        elapsed (atom 0)]
    (with-redefs [dispatch/launch-if-current!
                  (partial timing/delayed-admission! dispatch/launch-if-current! reads elapsed @clock)]
      (let [[result calls] (creation/execute fixture)]
        (is (= 2 @reads))
        (is (pos? @elapsed))
        (is (empty? (creation/posts calls)))
        (is (= :failed (get-in result [:anomaly/data :effect/transaction :effect/state])))))))

(deftest ^{:stratum 0} test-permit-close-disposes-of-pending-post-without-replay
  (creation/with-creatable
    (fn [fixture]
      (let [pending (java.util.concurrent.CompletableFuture.)
            permit! dispatch/launch-if-current!
            fail! (fn [& args] (apply permit! args) (throw (java.io.IOException.)))]
        (with-redefs [dispatch/launch-if-current! fail!]
          (let [[result calls] (creation/execute-response fixture pending (constantly nil))]
            (is (= 1 (count (creation/posts calls))))
            (is (.isCancelled pending))
            (is (= :unknown-outcome (get-in result [:anomaly/data :effect/transaction :effect/state])))))))))

(deftest ^{:stratum 0} test-expired-start-stays-unsubmitted-when-permit-release-fails
  (creation/with-creatable
    (fn [{:keys [host/runtime] :as fixture}]
      (let [permit! dispatch/launch-if-current!
            start! http/start!
            starts (atom 0)
            fail! (fn [& args] (apply permit! args) (throw (java.io.IOException.)))]
        (with-redefs [dispatch/launch-if-current! fail!
                      http/start! (fn [prepared]
                                    (swap! starts inc)
                                    (start! (assoc prepared ::http/until (System/nanoTime))))]
          (let [[result calls] (creation/execute fixture)
                record (get-in result [:anomaly/data :effect/transaction])]
            (is (= 1 @starts))
            (is (empty? (creation/posts calls)))
            (is (= :failed (:effect/state record)))
            (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))))))))

(deftest ^{:stratum 0} test-rejected-provider-never-enters-dispatch
  (let [prepare! provider/prepare-handoff
        rejected (constantly (admission/admit nil nil nil))
        unavailable (fn [runtime record dispatch]
                      (with-redefs [config/load-config-resource (fn [& _] (throw (java.io.IOException.)))]
                        (is (= :invalid-input (:anomaly/type (provider/submit! nil runtime record dispatch))))
                        (prepare! runtime record dispatch)))]
    (doseq [[prepare reason] [[rejected :load/provider-rejected] [unavailable :load/preflight-unavailable]]]
      (creation/with-creatable
        (fn [{:keys [host/runtime] :as fixture}]
          (with-redefs [provider/prepare-handoff prepare]
            (let [[result calls] (creation/execute fixture)
                  record (get-in result [:anomaly/data :effect/transaction])]
              (is (empty? (creation/posts calls)))
              (is (= :failed (:effect/state record)))
              (is (= (msg/ts reason) (:effect/failure record)))
              (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))
              (is (= [:proposed :failed] (mapv :opsv/effect-state (forward/dispositions fixture)))))))))))

(defn- ^{:stratum 0} not-submitted! [{:keys [host/runtime] :as fixture}]
  (let [fatal (AssertionError.)
        starts (atom 0)
        launch! (partial permit/release-fault! phase/execute-kubernetes-load-creation! fixture nil fatal nil)
        [[error interrupted?] calls] (with-redefs [http/start! (fn [_] (swap! starts inc) nil)] (launch!))
        id (get-in fixture [:input :load :limits :effect/id])
        record (effect/read-record (:effects-directory runtime) id)]
    (is (identical? fatal error))
    (is (false? interrupted?))
    (is (= 1 @starts))
    (is (empty? (creation/posts calls)))
    (is (= :failed (:effect/state record)))
    (is (= (msg/ts :load/submission-refused) (:effect/failure record)))
    (is (= [:proposed :committing :failed] (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record)))))))

(defn- ^{:stratum 0} check-creation! [interruption fixture]
  (let [id (get-in fixture [:input :load :limits :effect/id])
        [suppressed current] (permit/submitted! phase/execute-kubernetes-load-creation! creation/posts id interruption fixture)]
    (is (= (if interruption [interruption] []) suppressed))
    (is (some? (:grant/revoked-at current)))))

(defn- ^{:stratum 0} check-replica! [fixture]
  (let [id (get-in fixture [:request :effect/id])
        [suppressed current] (permit/submitted! phase/execute-kubernetes-replica-trial! trial/mutations id nil fixture)]
    (is (empty? suppressed))
    (is (some? (:grant/revoked-at current)))))

(defn- ^{:stratum 0} failed-revocation! [fixture]
  (let [id (get-in fixture [:input :load :limits :effect/id])
        submit! (partial permit/submitted! phase/execute-kubernetes-load-creation! creation/posts id nil)
        failure (anomaly/anomaly :unavailable "private message" {:private "provider data"})
        [suppressed current] (with-redefs [grant/revoke-stored! (constantly failure)] (submit! fixture))
        diagnostic (first suppressed)]
    (is (some? (:grant/id current)))
    (is (nil? (:grant/revoked-at current)))
    (is (= 1 (count suppressed)))
    (is (= (msg/ts :effect/revocation-unconfirmed) (some-> diagnostic ex-message)))
    (is (= {:grant/revocation-failure :unconfirmed} (ex-data diagnostic)))
    (is (nil? (some-> diagnostic ex-cause)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-fatal-release-after-known-non-submission-escapes
  (creation/with-creatable not-submitted!))

(deftest ^{:stratum 1} test-fatal-release-escapes-after-disposal-audit-and-revocation
  (creation/with-creatable (partial check-creation! nil)))

(deftest ^{:stratum 1} test-interrupted-audit-cannot-mask-fatal-release
  (creation/with-creatable (partial check-creation! (InterruptedException.))))

(deftest ^{:stratum 1} test-fatal-release-after-replica-patch
  (trial/with-executable check-replica!))

(deftest ^{:stratum 1} test-returned-revocation-failure-survives-fatal-release-without-provider-data
  (creation/with-creatable failed-revocation!))

(defn- ^{:stratum 1} interrupted! [stage states posts {:keys [host/runtime] :as fixture}]
  (let [[[result calls] restored?]
        (with-redefs [admission/admit (if (= :admission stage) interrupt! admission/admit)
                      http/prepare (if (= :prepare stage) interrupt! http/prepare)
                      http/start! (if (= :start stage) interrupt! http/start!)
                      http/observe! (if (= :observe stage) interrupt! http/observe!)]
          (faults/capture-interruption! (partial creation/execute fixture)))
        record (get-in result [:anomaly/data :effect/transaction])]
    (is restored?)
    (when (= :admission stage)
      (is (= (msg/ts :load/preflight-interrupted) (:effect/failure record))))
    (is (= posts (count (creation/posts calls))))
    (is (= (peek states) (:effect/state record)))
    (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))
    (is (= states (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record)))))))

(deftest ^{:stratum 1} test-expiry-during-last-grant-read-refuses-creation
  (creation/with-creatable final-read!))

(defn- ^{:stratum 1} check-refusal! [execute mutations change {:keys [host/supervisor host/clock] :as fixture}]
  (let [reached? (atom false)
        change! (partial lose-authority! change fixture)]
    (with-redefs [http/prepare (partial prepare-and-change! http/prepare change! reached?)]
      (let [[result calls] (execute fixture)]
        (is @reached?)
        (is (= :failed (get-in result [:anomaly/data :effect/transaction :effect/state])))
        (is (empty? (mutations calls)))
        (is (true? (:effects-settled? (phase/stop-supervised-runs! supervisor @clock))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} authority-loss-during-preparation-refuses-pod-creation
  (doseq [change [:stop :expiry :revoke :policy]]
    (creation/with-creatable (partial check-refusal! creation/execute creation/posts change))))

(deftest ^{:stratum 2} test-interrupt-restored-only-after-record-audit-and-revocation
  (let [submitted [:proposed :committing :unknown-outcome]]
    (doseq [[stage states posts] [[:admission [:proposed :failed] 0]
                                  [:prepare [:proposed :committing :failed] 0]
                                  [:start submitted 0] [:observe submitted 1]]]
      (creation/with-creatable (partial interrupted! stage states posts)))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test))
