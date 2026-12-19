;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-publication-wait-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-window :as window]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-execution-fixtures :as load]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]])
  (:import [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop-after-proposal! [record! stop! & args]
  (let [record (apply record! args)]
    (when (= :proposed (:effect/state record)) (stop! (:effect/id record)))
    record))

(defn- ^{:stratum 0} verify-refusal! [runtime id [result calls] mutations]
  (let [record (effect/read-record (:effects-directory runtime) id)]
    (is (anomaly/anomaly? result))
    (is (= :failed (:effect/state record)))
    (is (empty? (mutations calls)))))

(defn- ^{:stratum 0} expire-before-callback [read! elapsed]
  (fn
    ([] (read!))
    ([submit!]
     (read! (fn [context]
              (reset! elapsed (.toNanos (Duration/ofDays 1)))
              (submit! context))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stop! [execute mutations {:keys [host/runtime] :as fixture}]
  (let [proposed (atom nil)
        interrupt! (fn [id]
                     (reset! proposed id)
                     (is (false? (:effects-settled? (trial/change! :stop fixture)))))]
    (with-redefs [audit/record! (partial stop-after-proposal! audit/record! interrupt!)]
      (let [response (execute fixture)]
        (is (uuid? @proposed))
        (verify-refusal! runtime @proposed response mutations)))))

(defn- ^{:stratum 1} expire! [{:keys [host/runtime request] :as fixture}]
  (let [elapsed (atom 0)
        delayed (update-in fixture [:host/runtime :current-context] expire-before-callback elapsed)]
    (with-redefs [window/monotonic-nanos (partial deref elapsed)]
      (verify-refusal! runtime (:effect/id request) (trial/execute delayed) trial/mutations)
      (is (pos? @elapsed)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-stop-after-proposal-records-terminal-refusal
  (trial/with-executable (partial stop! trial/execute trial/mutations))
  (load/with-creatable (partial stop! load/execute load/posts)))

(deftest ^{:stratum 2} test-publication-wait-can-consume-the-remaining-grant-lifetime
  (trial/with-executable expire!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-publication-wait-integration-test))
