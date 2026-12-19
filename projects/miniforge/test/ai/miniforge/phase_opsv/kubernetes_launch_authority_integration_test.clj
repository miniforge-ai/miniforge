;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-authority-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-expiry! [{:keys [host/runtime host/clock request] :as fixture}]
  (let [reads (atom 0)
        elapsed (atom 0)]
    (with-redefs [authority/call! (partial timing/delayed-admission! authority/call! reads elapsed @clock)]
      (let [[result calls] (trial/execute fixture)
            record (effect/read-record (:effects-directory runtime) (:effect/id request))]
        (is (= 2 @reads))
        (is (pos? @elapsed))
        (is (anomaly/anomaly? result))
        (is (= :failed (:effect/state record)))
        (is (empty? (trial/mutations calls)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-expiry-during-the-final-durable-read-refuses-the-patch
  (trial/with-executable check-expiry!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-launch-authority-integration-test))
