;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-exclusion-integration-test
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} timeout-ms 15000)

(deftest ^{:stratum 0} test-stop-during-start-persists-revocation-before-the-pending-reply
  (trial/with-executable
    (fn [{:keys [host/supervisor host/clock] :as fixture}]
      (let [pending (CompletableFuture.)
            start! http/start!
            observe! http/observe!
            stop! (fn [prepared]
                    (let [handle (start! prepared)
                          report (phase/stop-supervised-runs! supervisor @clock)]
                      (is (false? (:cleanup-confirmed? report)))
                      (is (nil? (:grant/revoked-at (trial/current-grant fixture))))
                      handle))
            confirm! (fn [& args]
                       (is (not (.isDone pending)))
                       (is (some? (:grant/revoked-at (trial/current-grant fixture))))
                       (.complete pending (trial/response fixture))
                       (apply observe! args))]
        (try
          (with-redefs [http/start! stop! http/observe! confirm!]
            (let [[result calls] (trial/execute-response fixture pending (constantly nil))]
              (is (= :succeeded (:effect/state result)))
              (is (= 1 (count (trial/mutations calls))))))
          (finally (.cancel pending true)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit! [start! {:keys [entered writing order]} prepared]
  (deliver entered true)
  (is (true? (deref writing timeout-ms false)))
  (let [handle (start! prepared)]
    (swap! order conj :submitted)
    handle))

(defn- ^{:stratum 1} change! [fixture {:keys [entered writing order]}]
  (when (true? (deref entered timeout-ms false))
    (let [revocation (trial/change! :revoke fixture)]
      (is (= :conflict (:anomaly/type revocation))))
    (deliver writing true)
    (trial/change! :policy fixture)
    (swap! order conj :published)))

(defn- ^{:stratum 1} observe! [observe worker fixture ^CompletableFuture pending & args]
  (is (= [:submitted :published] (deref worker timeout-ms ::timeout)))
  (is (not (.isDone pending)))
  (is (some? (:grant/revoked-at (trial/change! :revoke fixture))))
  (.complete pending (trial/response fixture))
  (apply observe args))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-policy-and-grant-exclude-a-writer-through-start-only
  (trial/with-executable
    (fn [fixture]
      (let [pending (CompletableFuture.)
            signals {:entered (promise) :writing (promise) :order (atom [])}
            worker (future (change! fixture signals))]
        (try
          (with-redefs [http/start! (partial submit! http/start! signals)
                        http/observe! (partial observe! http/observe! worker fixture pending)]
            (let [[result calls] (trial/execute-response fixture pending (constantly nil))]
              (is (= :succeeded (:effect/state result)))
              (is (= 1 (count (trial/mutations calls))))))
          (finally
            (deliver (:entered signals) false)
            (.cancel pending true)
            (future-cancel worker)))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-launch-exclusion-integration-test))
