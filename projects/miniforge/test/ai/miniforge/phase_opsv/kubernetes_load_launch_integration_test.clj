;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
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

(defn- ^{:stratum 0} pending-post! [fixture]
  (let [pending (java.util.concurrent.CompletableFuture.)
        fail! (partial permit/fail-after! dispatch/launch-if-current! (java.io.IOException.))]
    (with-redefs [dispatch/launch-if-current! fail!]
      (let [[result calls] (creation/execute-response fixture pending (constantly nil))]
        (is (= 1 (count (creation/posts calls))))
        (is (.isCancelled pending))
        (is (= :unknown-outcome (get-in result [:anomaly/data :effect/transaction :effect/state])))))))

(defn- ^{:stratum 0} expire! [starts start! prepared]
  (swap! starts inc)
  (start! (assoc prepared ::http/until (System/nanoTime))))

(defn- ^{:stratum 0} unreadable [prepare! submit! runtime record dispatch]
  (with-redefs [config/load-config-resource (fn [& _] (throw (java.io.IOException.)))]
    (is (= :invalid-input (:anomaly/type (submit! nil runtime record dispatch))))
    (prepare! runtime record dispatch)))

(defn- ^{:stratum 0} check-rejection! [execute mutations reason {:keys [host/runtime] :as fixture}]
  (let [[result calls] (execute fixture)
        record (get-in result [:anomaly/data :effect/transaction])]
    (is (empty? (mutations calls)))
    (is (= :failed (:effect/state record)))
    (is (= (msg/ts reason) (:effect/failure record)))
    (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))
    (is (= [:proposed :failed] (mapv :opsv/effect-state (forward/dispositions fixture))))))

(def ^{:stratum 0 :private true} pod-launch
  [phase/execute-kubernetes-load-creation! creation/posts [:input :load :limits :effect/id] :load/submission-refused])

(def ^{:stratum 0 :private true} replica-launch
  [phase/execute-kubernetes-replica-trial! trial/mutations [:request :effect/id] :replicas/submission-refused])

(defn- ^{:stratum 0} check-settlement! [submitted? refused? [_ _ path reason] {:keys [host/runtime] :as fixture}]
  (let [id (get-in fixture path)
        record (effect/read-record (:effects-directory runtime) id)
        outcome (if submitted? :unknown-outcome :failed)
        states (cond-> [:proposed :committing] (not refused?) (conj outcome))]
    (is (= (peek states) (:effect/state record)))
    (when (= :failed (peek states))
      (is (= (msg/ts reason) (:effect/failure record))))
    (is (= states (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record)))))))

(defn- ^{:stratum 0} confirmed! [[execute! mutations path] interruption fixture]
  (let [[suppressed current] (permit/submitted! execute! mutations (get-in fixture path) interruption fixture)]
    (is (= (if interruption [interruption] []) suppressed))
    (is (some? (:grant/revoked-at current)))))

(defn- ^{:stratum 0} revoke! [mode attempts failure original & args]
  (let [attempt (swap! attempts inc)]
    (cond
      (= :return mode) failure
      (= 1 attempt) (throw (java.io.IOException.))
      (= :retry-success mode) (apply original args)
      (= :retry-return mode) failure
      :else (throw (java.io.IOException.)))))

(defn- ^{:stratum 0} capture-stage! [stage fixture]
  (letfn [(interrupt! [& _] (throw (InterruptedException.)))]
    (with-redefs [provider/prepare-handoff (if (= :admission stage) interrupt! provider/prepare-handoff)
                  http/prepare (if (= :prepare stage) interrupt! http/prepare)
                  http/start! (if (= :start stage) interrupt! http/start!)
                  http/observe! (if (= :observe stage) interrupt! http/observe!)]
      (faults/capture-interruption! (partial creation/execute fixture)))))

(defn- ^{:stratum 0} launch-fault! [execute! stage refusal fixture pending fatal starts]
  (let [commit! effect/commit-current!
        first! (partial permit/fail-after! dispatch/invoke! fatal)]
    (with-redefs [dispatch/invoke! (if (= :first stage) first! dispatch/invoke!)
                  dispatch/launch-if-current! (if (= :before stage) (fn [& _] (throw fatal)) dispatch/launch-if-current!)
                  http/start! (partial permit/start-at! stage starts http/start!)
                  effect/commit-current! (if refusal (partial permit/refuse-settlement! refusal commit!) commit!)]
      (permit/release-fault! execute! fixture pending fatal nil))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} settlement! [[execute! mutations :as launch] stage refusal fixture]
  (let [fatal (AssertionError.)
        starts (atom 0)
        pending (java.util.concurrent.CompletableFuture.)
        [[error interrupted?] calls] (launch-fault! execute! stage refusal fixture pending fatal starts)
        submitted? (= :submitted stage)
        errors (.getSuppressed fatal)]
    (is (identical? fatal error))
    (is (false? interrupted?))
    (is (= (if (#{:before :first} stage) 0 1) @starts))
    (is (= (if submitted? 1 0) (count (mutations calls))))
    (is (= submitted? (.isCancelled pending)))
    (check-settlement! submitted? refusal launch fixture)
    (is (= (if refusal [{:effect/settlement-failure :unconfirmed}] []) (mapv ex-data errors)))
    (is (every? (comp nil? ex-cause) errors))
    (when refusal (is (= (msg/ts :effect/settlement-unconfirmed) (ex-message (first errors)))))))

(defn- ^{:stratum 1} failed-revocation! [mode audit fixture]
  (let [id (get-in fixture [:input :load :limits :effect/id])
        failure (anomaly/anomaly :unavailable "private message" {:private "provider data"})
        audit? (= :return audit)
        interrupted (when (= :interrupt audit) (InterruptedException.))
        submit! (partial permit/submitted! phase/execute-kubernetes-load-creation! creation/posts id (if audit? failure interrupted))
        attempts (atom 0)
        revoke (partial revoke! mode attempts failure grant/revoke-stored!)
        [errors current] (with-redefs [grant/revoke-stored! revoke] (submit! fixture))
        suppressed (if interrupted (pop errors) errors)
        revoked? (= :retry-success mode)
        keys (cond-> [] audit? (conj :opsv/audit-failure) (not revoked?) (conj :grant/revocation-failure))]
    (is (some? (:grant/id current)))
    (is (= revoked? (some? (:grant/revoked-at current))))
    (when interrupted
      (is (identical? interrupted (peek errors)))
      (is (empty? (.getSuppressed interrupted))))
    (is (= (if (= :return mode) 1 2) @attempts))
    (is (= (mapv #(hash-map % :unconfirmed) keys) (mapv ex-data suppressed)))
    (when audit? (is (= (msg/ts :effect/audit-unconfirmed) (some-> suppressed first ex-message))))
    (when-not revoked? (is (= (msg/ts :effect/revocation-unconfirmed) (some-> suppressed last ex-message))))
    (is (every? (comp nil? ex-cause) suppressed))))

(defn- ^{:stratum 1} expired-start! [{:keys [host/runtime] :as fixture}]
  (let [starts (atom 0)
        fail! (partial permit/fail-after! dispatch/launch-if-current! (java.io.IOException.))]
    (with-redefs [dispatch/launch-if-current! fail! http/start! (partial expire! starts http/start!)]
      (let [[result calls] (creation/execute fixture)
            record (get-in result [:anomaly/data :effect/transaction])]
        (is (= 1 @starts))
        (is (empty? (creation/posts calls)))
        (is (= :failed (:effect/state record)))
        (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))))))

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

(deftest ^{:stratum 1} test-permit-close-disposes-of-pending-post-without-replay
  (creation/with-creatable pending-post!))

(deftest ^{:stratum 1} test-rejected-provider-never-enters-dispatch
  (let [reject (constantly (provider/prepare-handoff nil nil nil))
        unavailable (partial unreadable provider/prepare-handoff provider/submit!)]
    (doseq [[prepare reason] [[reject :load/provider-rejected] [unavailable :load/preflight-unavailable]]]
      (with-redefs [provider/prepare-handoff prepare]
        (creation/with-creatable (partial check-rejection! creation/execute creation/posts reason))))))

(deftest ^{:stratum 1} test-fatal-release-after-replica-patch
  (trial/with-executable (partial confirmed! replica-launch nil)))

(defn- ^{:stratum 1} interrupted! [stage states posts {:keys [host/runtime] :as fixture}]
  (let [[[result calls] restored?] (capture-stage! stage fixture)
        record (get-in result [:anomaly/data :effect/transaction])]
    (is restored?)
    (when (= :admission stage)
      (is (= (msg/ts :load/preflight-interrupted) (:effect/failure record))))
    (is (= posts (count (creation/posts calls))))
    (is (= (peek states) (:effect/state record)))
    (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))
    (is (= states (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record)))))))

(deftest ^{:stratum 1} test-fatal-release-escapes-after-disposal-audit-and-revocation
  (creation/with-creatable (partial confirmed! pod-launch nil)))

(deftest ^{:stratum 1} test-interrupted-audit-cannot-mask-fatal-release
  (creation/with-creatable (partial confirmed! pod-launch (InterruptedException.))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-permit-errors-preserve-only-confirmed-settlement
  (doseq [refusal [nil :return :throw]]
    (trial/with-executable (partial settlement! replica-launch :first refusal))
    (doseq [stage [:first :before :nil-start :submitted]]
      (creation/with-creatable (partial settlement! pod-launch stage refusal)))))

(deftest ^{:stratum 2} test-returned-revocation-failure-survives-fatal-release-without-provider-data
  (doseq [mode [:return :retry-throw :retry-return :retry-success] audit [nil :return]]
    (creation/with-creatable (partial failed-revocation! mode audit)))
  (creation/with-creatable (partial failed-revocation! :return :interrupt)))

(deftest ^{:stratum 2} test-expired-start-stays-unsubmitted-when-permit-release-fails
  (creation/with-creatable expired-start!))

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
