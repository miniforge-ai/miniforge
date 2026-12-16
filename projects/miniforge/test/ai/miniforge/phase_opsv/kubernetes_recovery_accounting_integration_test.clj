;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-recovery-accounting-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as recovery]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unsettled-commit
  {:settled? false :state :committing})

(def ^{:stratum 0 :private true} worker-timeout-ms 15000)

(def ^{:stratum 0 :private true} stop-while-pending-timeout-ms 3000)

(defn- ^{:stratum 0} stop-status! [{:keys [host/supervisor host/runtime host/clock request]}]
  (let [report (phase/stop-supervised-runs! supervisor @clock)
        record (effect/read-record (:effects-directory runtime) (:effect/id request))]
    {:settled? (:effects-settled? report) :state (:effect/state record)}))

(defn- ^{:stratum 0} confirm-admission-return! [returned dispatch! & args]
  (let [result (apply dispatch! args)]
    (deliver returned true)
    result))

(defn- ^{:stratum 0} signal-observer! [returned observing observe! & args]
  (is (realized? returned) "trial admission has already returned at observation entry")
  (deliver observing true)
  (apply observe! args))

(defn- ^{:stratum 0} run-until-finished! [finished invoke!]
  (try (invoke!)
       (finally (deliver finished true))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stop-and-release! [scenario ^CompletableFuture pending]
  (let [stop-worker (future (stop-status! scenario))]
    (try
      ;; Keep the reply incomplete until a different thread has returned from stop.
      (is (= unsettled-commit (deref stop-worker stop-while-pending-timeout-ms ::timeout)))
      (is (not (.isDone pending)))
      (is (some? (:grant/revoked-at (trial/current-grant scenario))))
      (finally
        (.complete pending (trial/response scenario))
        (future-cancel stop-worker)))))

(defn- ^{:stratum 1} check-restoration! [scenario]
  (let [stopped (->> scenario (recovery/stop! :cancelled) recovery/safe-mode!)
        observed (atom nil)
        observe! http/observe!]
    (with-redefs [http/observe! (fn [& args]
                                 (reset! observed (stop-status! stopped))
                                 (apply observe! args))]
      (let [[result calls] (recovery/execute stopped)]
        (is (= :succeeded (:effect/state result)))
        (is (= 1 (count (recovery/mutations calls))))
        (is (= unsettled-commit @observed))))))

(defn- ^{:stratum 1} run-trial-while-stopping! [stop! ^CompletableFuture pending observing invoke!]
  (let [finished (promise)
        worker (future (run-until-finished! finished invoke!))]
    (try
      (is (true? (deref observing worker-timeout-ms false)))
      (stop! pending)
      (deref worker worker-timeout-ms nil)
      (finally
        (.cancel pending true)
        (let [finished? (deref finished worker-timeout-ms false)]
          (is (true? finished?))
          (when-not finished? (future-cancel worker)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} safe-mode-does-not-report-in-flight-restoration-as-settled
  (recovery/with-input check-restoration!))

(deftest ^{:stratum 2} stop-does-not-report-a-handed-off-replica-effect-as-settled
  (trial/with-executable
    (fn [scenario]
      (let [returned (promise)
            observing (promise)
            pending (CompletableFuture.)]
        (with-redefs [dispatch/dispatch! (partial confirm-admission-return! returned dispatch/dispatch!)
                      http/observe! (partial signal-observer! returned observing http/observe!)]
          (let [stop! (partial stop-and-release! scenario)
                [result calls] (trial/with-pending-response scenario pending
                                  (partial run-trial-while-stopping! stop! pending observing))]
            (is (= :succeeded (:effect/state result)))
            (is (= 1 (count (trial/mutations calls))))
            (is (true? (:effects-settled? (trial/change! :stop scenario))))))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-recovery-accounting-integration-test))
