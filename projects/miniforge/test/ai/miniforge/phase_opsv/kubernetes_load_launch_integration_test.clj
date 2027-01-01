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
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-start-provider :as release]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-provider :as replica]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-wire-fixtures :as wire]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-permit-release-fixtures :as permit]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-execution-fixtures :as creation]
            [ai.miniforge.phase-opsv.kubernetes-load-start-execution-fixtures :as start]
            [ai.miniforge.phase-opsv.messages :as msg]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare-and-change! [prepare change fixture reached? settings record]
  (let [prepared (prepare settings record)
        report (trial/change! change fixture)]
    (when (= :stop change) (is (false? (:effects-settled? report))))
    (when (= :revoke change) (is (some? (:grant/revoked-at report))))
    (reset! reached? true)
    prepared))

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

(defn- ^{:stratum 0} unreadable [prepare! submit! runtime record dispatch]
  (with-redefs [config/load-config-resource (fn [& _] (throw (java.io.IOException.)))]
    (is (= :invalid-input (:anomaly/type (submit! nil runtime record dispatch))))
    (prepare! runtime record dispatch)))

(defn- ^{:stratum 0} attempt-record! [writes expected [result calls]]
  (is (= expected (count (writes calls))))
  (get-in result [:anomaly/data :effect/transaction]))

(defn- ^{:stratum 0} check-record! [states reason {:keys [host/runtime] :as fixture} record]
  (is (= (peek states) (:effect/state record)))
  (when reason (is (= (msg/ts reason) (:effect/failure record))))
  (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))
  (is (= states (mapv :opsv/effect-state (forward/dispositions fixture))))
  (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record))))))

(def ^{:stratum 0 :private true} pod-launch
  [phase/execute-kubernetes-load-creation! creation/posts [:input :load :limits :effect/id] :load/submission-refused])

(def ^{:stratum 0 :private true} replica-launch
  [phase/execute-kubernetes-replica-trial! trial/mutations [:request :effect/id] :replicas/submission-refused])

(def ^{:stratum 0 :private true} gate-launch
  [phase/execute-kubernetes-load-start! start/mutations [:request :effect/id] :load/start-submission-refused])

(defn- ^{:stratum 0} confirmed! [[execute! mutations path] interruption fixture]
  (let [[suppressed current] (permit/submitted! execute! mutations (get-in fixture path) interruption fixture)]
    (is (= (if interruption [interruption] []) suppressed))
    (is (some? (:grant/revoked-at current)))))

(defn- ^{:stratum 0} revoke! [mode attempts failure original & args]
  (let [attempt (swap! attempts inc)]
    (cond
      (= :return mode) failure
      (= 1 attempt) (throw (ex-info (:anomaly/message failure) (:anomaly/data failure)))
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
        fail! (fn [& _] (throw fatal))
        first! (partial permit/fail-after! dispatch/invoke! fatal)]
    (with-redefs [dispatch/invoke! (if (= :first stage) first! dispatch/invoke!)
                  http/prepare (if (= :prepare stage) fail! http/prepare)
                  dispatch/launch-if-current! (if (= :before stage) fail! dispatch/launch-if-current!)
                  http/start! (partial permit/start-at! (= :nil-start stage) starts http/start!)
                  effect/commit-current! (if refusal (partial permit/refuse-settlement! refusal commit!) commit!)]
      (permit/release-fault! execute! fixture pending fatal nil))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} settlement! [[execute! mutations path reason] stage refusal fixture]
  (let [fatal (AssertionError.)
        starts (atom 0)
        pending (java.util.concurrent.CompletableFuture.)
        [[error interrupted?] calls] (launch-fault! execute! stage refusal fixture pending fatal starts)
        submitted? (= :submitted stage)
        states (cond-> [:proposed :committing] (not refusal) (conj (if submitted? :unknown-outcome :failed)))
        record (effect/read-record (get-in fixture [:host/runtime :effects-directory]) (get-in fixture path))
        errors (.getSuppressed fatal)]
    (is (identical? fatal error))
    (is (false? interrupted?))
    (is (= (if (#{:first :prepare :before} stage) 0 1) @starts))
    (is (= (if submitted? 1 0) (count (mutations calls))))
    (is (= submitted? (.isCancelled pending)))
    (check-record! states (when (= :failed (peek states)) reason) fixture record)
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
    (is (= (if (or interrupted (= :return mode)) 1 2) @attempts))
    (is (= (mapv #(hash-map % :unconfirmed) keys) (mapv ex-data suppressed)))
    (when audit? (is (= (msg/ts :effect/audit-unconfirmed) (some-> suppressed first ex-message))))
    (when-not revoked? (is (= (msg/ts :effect/revocation-unconfirmed) (some-> suppressed last ex-message))))
    (is (every? (comp nil? ex-cause) suppressed))))

(defn- ^{:stratum 1} release-io-failure! [expired? fixture]
  (let [starts (atom 0)
        pending (java.util.concurrent.CompletableFuture.)
        outcome (if expired? :failed :unknown-outcome)
        fail! (partial permit/fail-after! dispatch/launch-if-current! (java.io.IOException.))]
    (with-redefs [dispatch/launch-if-current! fail! http/start! (partial permit/start-at! expired? starts http/start!)]
      (let [attempt (creation/execute-response fixture pending (constantly nil))]
        (is (= 1 @starts))
        (is (= (not expired?) (.isCancelled pending)))
        (check-record! [:proposed :committing outcome] nil fixture (attempt-record! creation/posts (if expired? 0 1) attempt))))))

(deftest ^{:stratum 1} test-expiry-during-last-grant-read-refuses-creation
  (creation/with-creatable final-read!))

(defn- ^{:stratum 1} check-refusal! [execute writes change {:keys [host/supervisor host/clock] :as fixture}]
  (let [reached? (atom false)]
    (with-redefs [http/prepare (partial prepare-and-change! http/prepare change fixture reached?)]
      (let [record (attempt-record! writes 0 (execute fixture))]
        (is @reached?)
        (is (= :failed (:effect/state record)))
        (is (true? (:effects-settled? (phase/stop-supervised-runs! supervisor @clock))))))))

(defn- ^{:stratum 1} check-rejection! [execute writes reason fixture]
  (check-record! [:proposed :failed] reason fixture (attempt-record! writes 0 (execute fixture))))

(defn- ^{:stratum 1} fatal-preflight! [[execute! mutations path] reason fixture]
  (let [fatal (AssertionError.)
        fail! (fn [& _] (throw fatal))
        [[error interrupted?] calls] (with-redefs [provider/prepare-handoff fail!
                                                   release/prepare-handoff fail!
                                                   replica/prepare-handoff fail!]
                                       (wire/with-response execute! fixture nil (constantly nil) permit/capture!))
        record (effect/read-record (get-in fixture [:host/runtime :effects-directory]) (get-in fixture path))]
    (is (identical? fatal error))
    (is (false? interrupted?))
    (is (empty? (mutations calls)))
    (check-record! [:proposed :failed] reason fixture record)))

(defn- ^{:stratum 1} interrupted! [stage states posts fixture]
  (let [[attempt restored?] (capture-stage! stage fixture)
        reason (when (= :admission stage) :load/preflight-interrupted)]
    (is restored?)
    (check-record! states reason fixture (attempt-record! creation/posts posts attempt))))

(deftest ^{:stratum 1} test-fatal-release-escapes-after-disposal-audit-and-revocation
  (trial/with-executable (partial confirmed! replica-launch nil))
  (doseq [interruption [nil (InterruptedException.)]]
    (creation/with-creatable (partial confirmed! pod-launch interruption))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-rejected-provider-never-enters-dispatch
  (let [reject (constantly (provider/prepare-handoff nil nil nil))]
    (doseq [[create launch reason]
            [[reject reject :load/provider-rejected]
             [(partial unreadable provider/prepare-handoff provider/submit!)
              (partial unreadable release/prepare-handoff release/submit!)
              :load/preflight-unavailable]]]
      (with-redefs [provider/prepare-handoff create release/prepare-handoff launch]
        (creation/with-creatable (partial check-rejection! creation/execute creation/posts reason))
        (start/with-startable (partial check-rejection! start/execute start/mutations reason))))))

(deftest ^{:stratum 2} test-permit-errors-preserve-only-confirmed-settlement
  (doseq [refusal [nil :return :throw]]
    (trial/with-executable (partial settlement! replica-launch :first refusal))
    (start/with-startable (partial settlement! gate-launch :prepare refusal))
    (doseq [stage [:first :prepare :before :nil-start :submitted]]
      (creation/with-creatable (partial settlement! pod-launch stage refusal)))))

(deftest ^{:stratum 2} fatal-preflight-settles-before-rethrowing-without-entering-dispatch
  (trial/with-executable (partial fatal-preflight! replica-launch :replicas/preflight-unavailable))
  (creation/with-creatable (partial fatal-preflight! pod-launch :load/preflight-unavailable))
  (start/with-startable (partial fatal-preflight! gate-launch :load/preflight-unavailable)))

(deftest ^{:stratum 2} test-returned-revocation-failure-survives-fatal-release-without-provider-data
  (doseq [mode [:return :retry-throw :retry-return :retry-success]
          audit (if (#{:return :retry-throw} mode) [nil :return :interrupt] [nil :return])]
    (creation/with-creatable (partial failed-revocation! mode audit))))

(deftest ^{:stratum 2} test-permit-exit-disposes-only-submitted-posts-without-replay
  (doseq [expired? [true false]]
    (creation/with-creatable (partial release-io-failure! expired?))))

(deftest ^{:stratum 2} test-authority-loss-during-preparation-refuses-creation-and-gate-release
  (doseq [change [:stop :expiry :revoke :policy]]
    (creation/with-creatable (partial check-refusal! creation/execute creation/posts change))
    (start/with-startable (partial check-refusal! start/execute start/mutations change))))

(deftest ^{:stratum 2} test-interrupt-restored-only-after-record-audit-and-revocation
  (let [submitted [:proposed :committing :unknown-outcome]]
    (doseq [[stage states posts] [[:admission [:proposed :failed] 0]
                                  [:prepare [:proposed :committing :failed] 0]
                                  [:start submitted 0] [:observe submitted 1]]]
      (creation/with-creatable (partial interrupted! stage states posts)))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test))
