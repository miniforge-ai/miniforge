;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-service.signed-job-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.job-contract.interface :as contract]
            [ai.miniforge.job-service.fixtures :as f]
            [ai.miniforge.job-service.interface :as jobs]
            [ai.miniforge.job-service.interface.signed :as signed]
            [ai.miniforge.job-store.interface :as store]
            [ai.miniforge.ledger-store.interface :as ledger-store]
            [ai.miniforge.ledger-store.interface.protocol :as ledger]
            [ai.miniforge.job-service.signed-job-fixtures :as sample]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} submit [svc]
  (jobs/submit! svc (f/as "alice") "key" (f/body "work")))

(deftest ^{:stratum 0} stored-requests-must-still-satisfy-the-wire-contract
  (let [{:keys [svc queue]} (sample/scenario)
        answer (jobs/submit! svc (f/as "alice") "key" (f/body "?"))
        id (get-in answer [:job-service/job :run-id])
        original (store/read-run (:store svc) id)
        scope (:job-store/scope original)
        launch (first @queue)
        malformed (assoc-in original [:job-store/request :inputs "task"] (str (char 0xd800)))]
    (doseq [bad [malformed (assoc-in original [:job-store/request :unexpected] true)]]
      (with-redefs [store/read-run (constantly bad)]
        (is (anomaly/anomaly? ((:launch/claim! launch))))
        (let [outcome (jobs/recover-admitted-run! svc scope id (constantly true))]
          (is (anomaly/anomaly? (:recovery/result outcome))))
        (is (= 1 (count @queue)))))
    (is (true? ((:launch/claim! launch))))
    (let [running (store/read-run (:store svc) id)
          changed (assoc running :job-store/request (:job-store/request malformed))]
      (with-redefs [store/read-run (constantly changed)]
        (is (nil? (signed/claimed-job svc (assoc launch :launch/inputs (get-in changed [:job-store/request :inputs])))))
        (let [outcome (jobs/recover-running-run! svc scope id (constantly true))]
          (is (anomaly/anomaly? (:recovery/result outcome))))
        (is (= 1 (count @queue)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-replay! [svc control id calls queue]
  (let [admission (identity/load-admission control id)
        claims (get-in admission [:identity :identity/claims])
        expected (second (first @calls))
        digest (contract/request-hash :submit (contract/read-submit (f/body "work")))]
    (is (= id (:workflow/id claims)))
    (is (= (f/id "alice") (:principal/id claims)))
    (is (= :governed (:execution/mode claims)))
    (is (= {:job/request-digest digest} (:job/intent expected)))
    (is (= [:admit :enqueue] (mapv first @calls)))
    (is (false? (:job-service/created? (submit svc))))
    (is (= :replay (first (peek @calls))))
    (is (= (:identity admission) (:identity (identity/load-admission control id))))
    (is (anomaly/anomaly? (jobs/submit! svc (f/as "alice") "key" (f/body "other"))))
    (is (= 1 (count @queue)))
    (is (not-any? #(contains? (first @queue) %) [:custody :store :authorize-job?]))))

(deftest ^{:stratum 1} correlate-lost-admission-acknowledgement-outside-the-write-fence
  (let [{:keys [queue ports control]} (sample/scenario)
        inside? (atom false)
        logged (atom [])
        fence (fn [commit! refused]
                (reset! inside? true)
                (commit!)
                (reset! inside? false)
                refused)
        log! (fn [event] (swap! logged conj [@inside? event]))
        svc (signed/service (assoc ports :write-fence! fence :execution-log log!) control)]
    (is (= :not-write-ready (f/error-code (submit svc))))
    (let [id (get-in @logged [0 1 :execution/run-id])]
      (is (uuid? id))
      (is (= id (get-in (store/read-run (:store svc) id) [:job-store/run :run/id])))
      (is (= [[false {:execution/run-id id :execution/stage :admit
                      :execution/failure :anomalies.job-service/not-write-ready}]] @logged)))
    (is (empty? @queue))))

(deftest ^{:stratum 1} recovery-cannot-issue-a-missing-identity
  (doseq [failure [:offline :admit]]
    (let [{:keys [calls queue deny ports control]} (sample/scenario)
          logged (atom [])
          svc (signed/service (assoc ports :execution-log #(swap! logged conj %)) control)
          scope [(str (f/id "tenant-a")) (str (f/id "alice"))]]
      (is (anomaly/anomaly? (signed/service (dissoc ports :write-fence!) control)))
      (reset! deny failure)
      (is (= :not-write-ready (f/error-code (submit svc))))
      (is (empty? @(:store control)))
      (reset! deny nil)
      (reset! calls [])
      (is (= :not-write-ready (f/error-code (submit svc))))
      (let [reports (jobs/recover-admitted! svc scope (constantly true))
            id (:recovery/run-id (first reports))]
        (is (= 1 (count reports)))
        (is (uuid? id))
        (is (= (mapv (fn [stage] {:execution/run-id id :execution/stage stage
                                  :execution/failure :anomalies.job-service/not-write-ready})
                     [:admit :enqueue])
               @logged))
        (is (anomaly/anomaly? (:recovery/result (first reports)))))
      (is (empty? @queue))
      (is (empty? @calls)))))

(deftest ^{:stratum 1} the-queue-and-the-worker-must-still-match-the-protected-declaration
  (let [{:keys [svc queue]} (sample/scenario)
        id (get-in (submit svc) [:job-service/job :run-id])
        original (store/read-run (:store svc) id)
        scope (:job-store/scope original)
        claim! (:launch/claim! (first @queue))]
    (doseq [bad [(assoc-in original [:job-store/request :inputs "task"] "other")
                 (assoc-in original [:job-store/request :resources] {:memory-mib 16})
                 (assoc-in original [:job-store/run :run/policy-revision] "r2")
                 (assoc-in original [:job-store/scope 1] (str (random-uuid)))]]
      (with-redefs [store/read-run (constantly bad)]
        (is (anomaly/anomaly? (claim!)))
        (jobs/recover-admitted-run! svc (:job-store/scope bad) id (constantly true))
        (is (= 1 (count @queue)))))
    (is (= 0 (get-in (store/read-run (:store svc) id) [:job-store/run :run/attempt])))
    (jobs/recover-admitted-run! svc scope id (constantly true))
    (is (= 2 (count @queue)))))

(deftest ^{:stratum 1} do-not-sign-a-different-resolution
  (doseq [change [#(assoc % :principal/id (random-uuid))
                  #(assoc % :policy/revision "superseded")
                  #(assoc-in % [:inputs :workflow/definition :workflow/version] "1.2.3")
                  #(assoc-in % [:inputs :workflow/intent] {:job/request-digest "other"})]]
    (let [{:keys [ports control queue]} (sample/scenario)
          resolve! (fn [expected actor] (change (sample/resolve-job expected actor)))
          svc (signed/service ports (assoc control :resolve-inputs resolve!))]
      (is (= :not-write-ready (f/error-code (submit svc))))
      (is (empty? @(:store control)))
      (is (empty? @queue)))))

(deftest ^{:stratum 1} a-signed-refusal-is-reported-without-queueing-the-job
  (let [{:keys [ports control deny queue]} (sample/scenario)
        reports (atom [])
        svc (signed/service (assoc ports :execution-log #(swap! reports conj %)) control)]
    (reset! deny :enqueue)
    (let [answer (submit svc)
          id (get-in answer [:job-service/job :run-id])
          scope (:job-store/scope (store/read-run (:store svc) id))
          report (fn [stage] {:execution/run-id id :execution/stage stage
                              :execution/failure :anomalies.job-service/not-write-ready})]
      ;; Admission is durable even if queueing fails. Recovery must use the same job.
      (is (true? (:job-service/created? answer)))
      (is (empty? @queue))
      (is (= [(report :enqueue)] @reports))
      (reset! deny nil)
      (jobs/recover-admitted-run! svc scope id (constantly true))
      (is (= 1 (count @queue)))
      (is (true? ((:launch/claim! (first @queue)))))
      (reset! deny :recover)
      (let [outcome (jobs/recover-running-run! svc scope id (constantly true))]
        (is (anomaly/anomaly? (:recovery/result outcome))))
      (is (= 1 (count @queue)))
      (is (= [(report :enqueue) (report :recover)] @reports))
      (reset! deny nil)
      (jobs/recover-running-run! svc scope id (constantly true))
      (is (= 2 (count @queue)))
      (reset! deny :reclaim)
      (let [recovery (peek @queue)]
        (is (anomaly/anomaly? ((:launch/claim! recovery))))
        (is (nil? ((:launch/finish! recovery) :succeeded))))
      (is (= [(report :enqueue) (report :recover) (report :reclaim)] @reports)))))

(deftest ^{:stratum 1} an-interrupted-create-reports-the-original-claim-id
  (let [{:keys [ports control queue]} (sample/scenario)
        inner (ledger-store/memory-ledger)
        interrupted (reify ledger/LedgerStore
                      (read-entry [_ k] (ledger/read-entry inner k))
                      (entries [_] (ledger/entries inner))
                      (write-entry! [_ k revision entry]
                        (if (contains? entry :job-store/run)
                          (anomaly/sub-anomaly :unavailable :anomalies.agent-environment/ledger-unavailable "down" {})
                          (ledger/write-entry! inner k revision entry))))
        original (random-uuid)
        retry (random-uuid)
        logged (atom [])
        open (fn [backend id]
               (signed/service (assoc ports :store (store/ledger-backed-store backend)
                                      :run-id (constantly id) :execution-log #(swap! logged conj %))
                               control))]
    (is (anomaly/anomaly? (submit (open interrupted original))))
    (is (empty? @logged))
    (let [restarted (open inner retry)]
      (is (= :not-write-ready (f/error-code (submit restarted))))
      (is (= original (get-in (store/read-run (:store restarted) original) [:job-store/run :run/id])))
      (is (anomaly/anomaly? (store/read-run (:store restarted) retry)))
      (is (= [{:execution/run-id original :execution/stage :admit
               :execution/failure :anomalies.job-service/not-write-ready}] @logged))
      (is (empty? @(:store control)))
      (is (empty? @queue)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} admission-and-both-worker-claims-require-signed-state
  (let [{:keys [svc control calls queue deny]} (sample/scenario)
        answer (submit svc)
        id (get-in answer [:job-service/job :run-id])
        launch (first @queue)
        scope (:job-store/scope (store/read-run (:store svc) id))]
    (is (true? (:job-service/created? answer)))
    (is (= id (:launch/run-id launch)))
    (check-replay! svc control id calls queue)
    (is (nil? (signed/claimed-job svc launch)))
    (reset! deny :claim)
    (is (anomaly/anomaly? ((:launch/claim! launch))))
    (reset! deny nil)
    (is (true? ((:launch/claim! launch))))
    (let [claim (signed/claimed-job svc launch)]
      (is (= id (:workflow/id claim)))
      (is (= 1 (:job/attempt claim)))
      (is (= (get-in (identity/load-admission control id) [:identity :identity/digest])
             (:workflow/identity-digest claim))))
    (doseq [bad [(assoc launch :launch/attempt 2) (assoc launch :launch/inputs {})
                 (assoc launch :launch/recovery-attempt 1) (assoc launch :launch/resources {:memory-mib 1})]]
      (is (nil? (signed/claimed-job svc bad))))
    (reset! deny :dispatch)
    (is (nil? (signed/claimed-job svc launch)))
    (reset! deny nil)
    (jobs/recover-running-run! svc scope id (constantly true))
    (is (= 2 (count @queue)))
    (is (= 1 (:launch/recovery-attempt (peek @queue))))
    (reset! deny :reclaim)
    (is (anomaly/anomaly? ((:launch/claim! (peek @queue)))))
    (reset! deny :offline)
    (is (anomaly/anomaly? (submit svc)))
    (jobs/recover-running-run! svc scope id (constantly true))
    (is (= 2 (count @queue)))))

(comment ::protected-jobs)
