;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.run-control-recovery-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.pr-fixtures :as clock]
            [ai.miniforge.phase-opsv.run-control :as control]
            [ai.miniforge.phase-opsv.run-control-fixtures :as fixture]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} register! [supervisor]
  (:control (opsv/register-run-control! supervisor (random-uuid) "/tmp/not-used" (constantly true))))

(defn- ^{:stratum 0} throw-before-observation! [] (throw (IllegalStateException.)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} ordinary-stop-keeps-an-active-recovery-visible-until-it-finishes
  (let [supervisor (opsv/create-run-supervisor)
        run (register! supervisor)
        entered (promise)
        finish (promise)]
    (is (:stopped? (opsv/stop-supervised-runs! supervisor clock/now)))
    (let [work (future (control/track-recovery! run (partial fixture/await-work entered finish)))]
      (try
        (is (true? (deref entered fixture/wait-ms :timeout)))
        (let [snapshot (opsv/stop-supervised-runs! supervisor clock/now)]
          (is (false? (:effects-settled? snapshot)))
          (is (= 1 (get-in snapshot [:runs 0 :recovery-in-flight]))))
        (is (false? (:retired? (opsv/retire-run-control! run clock/now))))
        (deliver finish :observed)
        (is (= :observed (deref work fixture/wait-ms :timeout)))
        (is (:retired? (opsv/retire-run-control! run clock/now)))
        (is (anomaly/anomaly? (control/track-recovery! run throw-before-observation!)))
        (finally (deliver finish :cleanup) (future-cancel work))))))

(deftest ^{:stratum 1} recovery-error-releases-local-accounting
  (let [supervisor (opsv/create-run-supervisor)
        run (register! supervisor)]
    (is (thrown? IllegalStateException (control/track-recovery! run throw-before-observation!)))
    (is (:retired? (opsv/retire-run-control! run clock/now)))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.run-control-recovery-test))
