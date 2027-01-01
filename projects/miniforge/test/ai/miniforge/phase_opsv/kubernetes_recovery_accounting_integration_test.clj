;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-recovery-accounting-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-dispatch :as recovery-dispatch]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as recovery]
            [ai.miniforge.phase-opsv.kubernetes-handoff-workers :as worker]
            [ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures :as timing]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [deftest is]])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unsettled-commit
  {:settled? false :state :committing})

(def ^{:stratum 0 :private true} stop-while-pending-timeout-ms 3000)

(defn- ^{:stratum 0} stop-status! [{:keys [host/supervisor host/runtime host/clock request]}]
  (let [report (phase/stop-supervised-runs! supervisor @clock)
        record (effect/read-record (:effects-directory runtime) (:effect/id request))]
    {:settled? (:effects-settled? report) :state (:effect/state record)}))

(defn- ^{:stratum 0} confirm-admission-return! [returned dispatch! & args]
  (let [result (apply dispatch! args)]
    (deliver returned true)
    result))

(defn- ^{:stratum 0} change-after-preparation! [prepare change {:keys [host/runtime host/clock] :as fixture} settings record]
  (let [prepared (prepare settings record)
        id (:effect/grant-id record)]
    (case change
      :full-stop (forward/stop-record! fixture)
      :expiry (reset! clock (.plusNanos (:grant/expires-at (recovery/current-grant fixture id)) 1))
      :revoke (is (some? (:grant/revoked-at (grant/revoke-stored! (:authority-directory runtime) id
                                                                  :revocation/operator @clock))))
      :policy (recovery/deny-effect! fixture))
    prepared))

(defn- ^{:stratum 0} signal-observer! [returned observing observe! & args]
  (is (realized? returned) "trial admission has already returned at observation entry")
  (deliver observing true)
  (apply observe! args))

(defn- ^{:stratum 0} run-trial-while-stopping! [stop! ^CompletableFuture pending observing invoke!]
  (let [finished (promise)
        trial-worker (future (worker/run-until-finished! finished invoke!))]
    (try
      (is (true? (deref observing worker/timeout-ms false)))
      (stop! pending)
      (deref trial-worker worker/timeout-ms nil)
      (finally
        (.cancel pending true)
        (worker/join! finished trial-worker)))))

(defn- ^{:stratum 0} refused! [{:keys [host/runtime request] :as fixture}]
  (let [[_ calls requests] (recovery/execute fixture)
        retained (effect/read-record (:effects-directory runtime) (:effect/id request))]
    (is (= 1 (count requests)))
    (is (= :failed (:effect/state retained)))
    (is (empty? (recovery/mutations calls)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-restoration! [scenario]
  (let [stopped (->> scenario (recovery/stop! :cancelled) recovery/safe-mode!)
        returned (promise)
        observed (atom nil)
        observe! http/observe!]
    (with-redefs [dispatch/dispatch! (partial confirm-admission-return! returned dispatch/dispatch!)
                  http/observe! (fn [& args]
                                  (is (realized? returned))
                                  (reset! observed (stop-status! stopped))
                                  (apply observe! args))]
      (let [[result calls] (recovery/execute stopped)]
        (is (= :succeeded (:effect/state result)))
        (is (= 1 (count (recovery/mutations calls))))
        (is (= unsettled-commit @observed))))))

(defn- ^{:stratum 1} check-refusal! [change fixture]
  (with-redefs [http/prepare (partial change-after-preparation! http/prepare change fixture)]
    (refused! fixture)))

(defn- ^{:stratum 1} check-final-read! [guard {:keys [host/clock] :as fixture}]
  (let [reads (atom 0)
        elapsed (atom 0)]
    (with-redefs-fn {guard (partial timing/delayed-admission! @guard reads elapsed @clock)}
      (partial refused! fixture))
    (is (= 2 @reads))
    (is (pos? @elapsed))))

(defn- ^{:stratum 1} stop-and-release! [scenario ^CompletableFuture pending]
  (let [finished (promise)
        stop-worker (future (worker/run-until-finished! finished (partial stop-status! scenario)))]
    (try
      ;; Keep the reply incomplete until a different thread has returned from stop.
      (let [report (deref stop-worker stop-while-pending-timeout-ms ::timeout)]
        (is (= unsettled-commit report))
        (is (not (.isDone pending)))
        (when (= unsettled-commit report)
          (is (some? (:grant/revoked-at (trial/current-grant scenario))))))
      (finally
        (.complete pending (trial/response scenario))
        (worker/join! finished stop-worker)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} safe-mode-does-not-report-in-flight-restoration-as-settled
  (recovery/with-input check-restoration!))

(deftest ^{:stratum 2} test-expiry-during-final-restoration-read-refuses-patch
  (doseq [guard [#'authority/call! #'recovery-dispatch/launch-if-current!]]
    (recovery/with-input (partial check-final-read! guard))))

(deftest ^{:stratum 2} recovery-rechecks-authority-after-preparation
  (doseq [change [:expiry :revoke :policy :full-stop]]
    (recovery/with-input (partial check-refusal! change))))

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
            ;; Reading the closed forward fence does not issue another stop.
            (is (= {:stopped? true :in-flight 0}
                   (select-keys (actuation/mutation-status (get-in scenario [:host/runtime :fence]))
                                [:stopped? :in-flight])))))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-recovery-accounting-integration-test))
