;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-authority-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-window :as window]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-refusal! [{:keys [host/runtime request] :as fixture}]
  (let [[result calls] (trial/execute fixture)
        record (effect/read-record (:effects-directory runtime) (:effect/id request))]
    (is (anomaly/anomaly? result))
    (is (= :failed (:effect/state record)))
    (is (empty? (trial/mutations calls)))))

(defn- ^{:stratum 0} check-response! [{:keys [host/clock host/runtime request] :as fixture}]
  (let [prepare http/prepare
        observe! http/observe!
        deadline (atom nil)
        remaining-ms 100
        prepare! (fn [settings record]
                   (let [ready (prepare settings record)
                         expires (:grant/expires-at (trial/current-grant fixture))]
                     (reset! deadline (::http/until ready))
                     (is (< remaining-ms (io/remaining-ms @deadline)))
                     (reset! clock (.minusMillis expires remaining-ms))
                     ready))
        complete! (fn [settings handle statuses]
                    (is (= @deadline (::http/until handle)))
                    (trial/change! :expiry fixture)
                    (observe! settings handle statuses))]
    (with-redefs [http/prepare prepare! http/observe! complete! window/monotonic-nanos (constantly 0)]
      (let [[result calls] (trial/execute fixture)]
        (is (= 1 (count (trial/mutations calls))))
        (is (.isAfter @clock (:grant/expires-at (trial/current-grant fixture))))
        (is (= :succeeded (:effect/state result)))
        (is (= result (effect/read-record (:effects-directory runtime) (:effect/id request))))))))

(deftest ^{:stratum 0} test-permit-close-failure-disposes-the-submission-without-replay
  (trial/with-executable
    (fn [fixture]
      (let [pending (java.util.concurrent.CompletableFuture.)
            permit! dispatch/launch-if-current!
            fail! (fn [& args] (apply permit! args) (throw (java.io.IOException.)))]
        (with-redefs [dispatch/launch-if-current! fail!]
          (let [[result calls] (trial/execute-response fixture pending (constantly nil))]
            (is (= 1 (count (trial/mutations calls))))
            (is (.isCancelled pending))
            (is (= :unknown-outcome (get-in result [:anomaly/data :effect/transaction :effect/state])))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-response-retains-the-http-deadline-after-launch-authority-expires
  (trial/with-executable check-response!))

(deftest ^{:stratum 1} test-structured-final-check-failure-is-a-known-refusal
  (let [failure (anomaly/anomaly :unavailable "offline" {})]
    (doseq [refuse! [(constantly failure) (fn [& _] (throw+ failure))]]
      (with-redefs [dispatch/launch-if-current! refuse!]
        (trial/with-executable check-refusal!)))))

(defn- ^{:stratum 1} check-stale! [change boundary {:keys [host/clock] :as fixture}]
  (let [reads (atom 0)
        elapsed (atom 0)
        instrument (fn [operation]
                     (case change
                       :expiry (partial timing/delayed-admission! operation reads elapsed @clock)
                       :policy (partial timing/publishing-admission! operation reads #(trial/change! :policy fixture))))]
    (case boundary
      :admission (with-redefs [authority/call! (instrument authority/call!)] (check-refusal! fixture))
      :launch (with-redefs [dispatch/launch-if-current! (instrument dispatch/launch-if-current!)]
                (check-refusal! fixture)))
    (is (= 2 @reads))
    (when (= :expiry change) (is (pos? @elapsed)))))

(defn- ^{:stratum 1} check-revocation! [{:keys [host/clock] :as fixture}]
  (let [trace (atom [])
        now @clock]
    (with-redefs [authority/call! (partial timing/revoking-admission! authority/call! trace)]
      (check-refusal! fixture))
    (is (= [[:read nil] [:revoke now] [:read now]] @trace))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-expiry-during-the-final-durable-read-refuses-the-patch
  (doseq [boundary [:admission :launch]]
    (trial/with-executable (partial check-stale! :expiry boundary))))

(deftest ^{:stratum 2} test-policy-update-during-final-grant-read-refuses-the-patch
  (doseq [boundary [:admission :launch]]
    (trial/with-executable (partial check-stale! :policy boundary))))

(deftest ^{:stratum 2} test-revocation-during-the-host-clock-read-refuses-the-patch
  (trial/with-executable check-revocation!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-launch-authority-integration-test))
