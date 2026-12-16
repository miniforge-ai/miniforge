;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-replica-trial-admission-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.messages :as msg]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} after-disposition! [state record! action! & args]
  (let [record (apply record! args)]
    (when (= state (:effect/state record)) (action!))
    record))

(defn- ^{:stratum 0} armed-clock [armed? failure clock]
  (if @armed? (throw+ failure) (clock)))

(defn- ^{:stratum 0} armed-authority! [armed? failure current! & args]
  (if @armed? (throw+ failure) (apply current! args)))

(defn- ^{:stratum 0} retained-record [{:keys [host/runtime request]}]
  (effect/read-record (:effects-directory runtime) (:effect/id request)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-stop-after-proposal! [scenario]
  (with-redefs [audit/record! (partial after-disposition! :proposed audit/record! (partial trial/change! :stop scenario))]
    (let [[_ calls] (trial/execute scenario)
          record (retained-record scenario)]
      (is (= :failed (:effect/state record)))
      (is (empty? (trial/mutations calls))))))

(defn- ^{:stratum 1} check-fatal-clock! [{:keys [host/runtime] :as scenario}]
  (let [armed? (atom false)
        failure (AssertionError.)
        clock (partial armed-clock armed? failure (:clock runtime))]
    (with-redefs [audit/record! (partial after-disposition! :proposed audit/record! #(reset! armed? true))]
      (let [rethrown? (try+ (trial/execute (assoc-in scenario [:host/runtime :clock] clock))
                             false
                             (catch Error error (identical? failure error)))
            status (actuation/mutation-status (:fence runtime))]
        (is (true? rethrown?))
        (is (true? (:stopped? status)))
        (is (zero? (:in-flight status)))
        (is (some? (:grant/revoked-at (trial/current-grant scenario))))))))

(defn- ^{:stratum 1} check-closed-authority! [failure message-key scenario]
  (let [armed? (atom false)]
    (with-redefs [audit/record! (partial after-disposition! :committing audit/record! #(reset! armed? true))
                  grant/current (partial armed-authority! armed? failure grant/current)]
      (let [[_ calls] (trial/execute scenario)
            record (retained-record scenario)]
        (is (= :failed (:effect/state record)))
        (is (= (msg/ts message-key) (:effect/failure record)))
        (is (empty? (trial/mutations calls)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} stop-after-proposal-audit-persistently-refuses-the-replica-patch
  (trial/with-executable check-stop-after-proposal!))

(deftest ^{:stratum 2} fatal-replica-commit-clock-error-releases-the-slot-and-rethrows
  (trial/with-executable check-fatal-clock!))

(deftest ^{:stratum 2} authority-exception-before-launch-is-not-a-reconciliation-request
  (doseq [[failure message-key] [[(IllegalStateException.) :replicas/submission-refused]
                                 [(clojure.lang.ArityException. 0 (str #'grant/current)) :experiment/native-start-refused]]]
    (trial/with-executable (partial check-closed-authority! failure message-key))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-replica-trial-admission-integration-test))
