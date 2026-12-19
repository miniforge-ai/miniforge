;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-execution-fixtures :as creation]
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
    (with-redefs [authority/call! (partial timing/delayed-admission! authority/call! reads elapsed @clock)]
      (let [[result calls] (creation/execute fixture)]
        (is (= 2 @reads))
        (is (pos? @elapsed))
        (is (empty? (creation/posts calls)))
        (is (= :failed (get-in result [:anomaly/data :effect/transaction :effect/state])))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} interrupted! [stage states posts {:keys [host/runtime] :as fixture}]
  (let [[[result calls] restored?]
        (with-redefs [http/prepare (if (= :prepare stage) interrupt! http/prepare)
                      http/start! (if (= :start stage) interrupt! http/start!)
                      http/observe! (if (= :observe stage) interrupt! http/observe!)]
          (faults/capture-interruption! (partial creation/execute fixture)))
        record (get-in result [:anomaly/data :effect/transaction])]
    (is restored?)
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
    (doseq [[stage states posts] [[:prepare [:proposed :failed] 0] [:start submitted 0] [:observe submitted 1]]]
      (creation/with-creatable (partial interrupted! stage states posts)))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test))
