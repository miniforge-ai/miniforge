;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-recovery-accounting-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as recovery]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unsettled-commit
  {:settled? false :state :committing})

(defn- ^{:stratum 0} observe-during-stop! [observed observe! {:keys [host/supervisor host/runtime host/clock request]} & args]
  (let [report (phase/stop-supervised-runs! supervisor @clock)
        record (effect/read-record (:effects-directory runtime) (:effect/id request))]
    (reset! observed {:settled? (:effects-settled? report) :state (:effect/state record)})
    (apply observe! args)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-restoration! [scenario]
  (let [stopped (->> scenario (recovery/stop! :cancelled) recovery/safe-mode!)
        observed (atom nil)]
    (with-redefs [http/observe! (partial observe-during-stop! observed http/observe! stopped)]
      (let [[result calls] (recovery/execute stopped)]
        (is (= :succeeded (:effect/state result)))
        (is (= 1 (count (recovery/mutations calls))))
        (is (= unsettled-commit @observed))))))

(defn- ^{:stratum 1} check-replica-handoff! [scenario]
  (let [observed (atom nil)]
    (with-redefs [http/observe! (partial observe-during-stop! observed http/observe! scenario)]
      (let [[result calls] (trial/execute scenario)]
        (is (= :succeeded (:effect/state result)))
        (is (= 1 (count (trial/mutations calls))))
        (is (= unsettled-commit @observed))
        (is (true? (:effects-settled? (trial/change! :stop scenario))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} safe-mode-does-not-report-in-flight-restoration-as-settled
  (recovery/with-input check-restoration!))

(deftest ^{:stratum 2} stop-does-not-report-a-handed-off-replica-effect-as-settled
  (trial/with-executable check-replica-handoff!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-recovery-accounting-integration-test))
