;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.run-control-recovery-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.pr-fixtures :as clock]
            [ai.miniforge.phase-opsv.run-control :as control]
            [ai.miniforge.phase-opsv.run-control-fixtures :as fixture]
            [ai.miniforge.phase-opsv.run-control-state :as state]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} register! [supervisor]
  (:control (opsv/register-run-control! supervisor (random-uuid) "/tmp/not-used" (constantly true))))

(defn- ^{:stratum 0} throw-before-observation! [] (throw (IllegalStateException.)))

(defn- ^{:stratum 0} start-recovery-when-released! [run go entered finish]
  (when (true? (deref go fixture/wait-ms :timeout))
    (control/track-recovery! run (partial fixture/await-work entered finish))))

(defn- ^{:stratum 0} forget-after-recovery-starts! [forget! go entered run]
  (deliver go true)
  (is (true? (deref entered fixture/wait-ms :timeout)))
  (forget! run))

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

(deftest ^{:stratum 1} retirement-rechecks-recovery-after-a-zero-work-snapshot
  (let [run (register! (opsv/create-run-supervisor))
        go (promise)
        entered (promise)
        finish (promise)
        work (future (start-recovery-when-released! run go entered finish))
        racing-forget! (partial forget-after-recovery-starts! state/forget-idle! go entered)]
    (try
      (with-redefs [state/forget-idle! racing-forget!]
        (let [report (opsv/retire-run-control! run clock/now)]
          (is (zero? (:recovery-in-flight report)))
          (is (false? (:retired? report)))))
      (deliver finish :observed)
      (is (= :observed (deref work fixture/wait-ms :timeout)))
      (is (:retired? (opsv/retire-run-control! run clock/now)))
      (finally (deliver go false) (deliver finish :cleanup) (future-cancel work)))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.run-control-recovery-test))
