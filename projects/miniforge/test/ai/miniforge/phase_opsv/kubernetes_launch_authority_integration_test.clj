;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-authority-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-refusal! [{:keys [host/runtime request] :as fixture}]
  (let [[result calls] (trial/execute fixture)
        record (effect/read-record (:effects-directory runtime) (:effect/id request))]
    (is (anomaly/anomaly? result))
    (is (= :failed (:effect/state record)))
    (is (empty? (trial/mutations calls)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-expiry! [boundary {:keys [host/clock] :as fixture}]
  (let [reads (atom 0)
        elapsed (atom 0)
        delay-at (fn [stage operation]
                   (if (= stage boundary) (partial timing/delayed-admission! operation reads elapsed @clock) operation))]
    (with-redefs [authority/call! (delay-at :admission authority/call!)
                  dispatch/launch-blocked? (delay-at :launch dispatch/launch-blocked?)]
      (check-refusal! fixture))
    (is (= 2 @reads))
    (is (pos? @elapsed))))

(defn- ^{:stratum 1} check-revocation! [{:keys [host/clock] :as fixture}]
  (let [trace (atom [])
        now @clock]
    (with-redefs [authority/call! (partial timing/revoking-admission! authority/call! trace)]
      (check-refusal! fixture))
    (is (= [[:read nil] [:revoke now] [:read now]] @trace))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-expiry-during-the-final-durable-read-refuses-the-patch
  (doseq [boundary [:admission :launch]]
    (trial/with-executable (partial check-expiry! boundary))))

(deftest ^{:stratum 2} test-revocation-during-the-host-clock-read-refuses-the-patch
  (trial/with-executable check-revocation!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-launch-authority-integration-test))
