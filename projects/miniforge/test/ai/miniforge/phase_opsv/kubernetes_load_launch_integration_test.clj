;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-execution-fixtures :as creation]
            [ai.miniforge.phase-opsv.kubernetes-load-start-execution-fixtures :as start]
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

;------------------------------------------------------------------------------ Layer 1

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

(deftest ^{:stratum 2} authority-loss-during-preparation-refuses-gate-release
  (doseq [change [:stop :expiry :revoke :policy]]
    (start/with-startable (partial check-refusal! start/execute start/mutations change))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-load-launch-integration-test))
