;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-runner-environment.successor-test
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.file-durability.interface :as durability]
                        [ai.miniforge.job-runner-environment.launch :as launch]
            [ai.miniforge.job-runner-environment.session :as session]
            [ai.miniforge.job-runner-environment.supervisor :as supervisor]
            [ai.miniforge.job-runner-environment.continuation-recovery :as recovery]
            [ai.miniforge.job-runner-environment.fixture :as fixture]
            [ai.miniforge.job-runner-environment.interface :as hosted]
            [ai.miniforge.worker-model.interface :as model]
            [ai.miniforge.worker-model.interface.checkpoint-acceptance :as acceptance]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} authority-for [options]
  (model/hosted-authority (select-keys options [:environment :generate! :credential-ttl-seconds])))

(defn- ^{:stratum 0} candidate [binding]
  {:checkpoint/source binding
   :checkpoint/workflow {:workflow/id (:worker/run-id binding) :checkpoint/generation "fixture-generation"
                         :checkpoint/content-hash (hash/content-hash :checkpoint) :checkpoint/recorded-at (Instant/now)}
   :checkpoint/artifacts {}})

(defn- ^{:stratum 0} proof [candidate]
  {:proof/receipt-id (random-uuid) :proof/run-id (get-in candidate [:checkpoint/source :worker/run-id])
   :proof/sha256 (hash/content-hash :fixture-receipt) :proof/candidate-hash (hash/content-hash candidate)
   :proof/decision :approve})

(defn- ^{:stratum 0} lose-publication! [target lost? outage publish! tmp bytes place!]
  (cond
    @lost? outage
    (str/includes? (String. ^bytes bytes "UTF-8") target) (do (reset! lost? true) outage)
    :else (publish! tmp bytes place!)))

(defn- ^{:stratum 0} replacement-grant! [root acting original]
  (let [now (Instant/now)
        fresh (grant/issue {:principal (str (:acting/principal-id acting))
                            :effect-class (:grant/effect-class original) :scope (:grant/scope original)
                            :expires-at (.plusSeconds now 240)} now)]
    (grant/register! root fresh)
    fresh))

(deftest ^{:stratum 0} continuation-plan-receives-reloaded-settled-successor
  (let [source {:placement/id "source" :placement/state :settled :placement/outcome :failed}
        child (atom {:placement/id "child" :placement/state :pending :placement/outcome :failed})
        seen (atom nil)
        authority {:continuation-source! (constantly {:checkpoint/candidate :fixture})
                   :successor-placement! (fn [id] (if (= id "source") @child {:placement/absent? true}))}
        runtime {:authority authority
                 :continuation-plan! (fn [_ _ _ _ current _ _]
                                       (reset! seen current)
                                       (when (= :settled (:placement/state current))
                                         (anomaly/anomaly :unavailable "fixture next plan unavailable" {})))}
        cleanup! (fn [_] (swap! child assoc :placement/state :settled) true)]
    (is (= :pending (recovery/follow! runtime cleanup! (constantly {:fixture/workflow true}) (random-uuid) {} {} source)))
    (is (= @child @seen))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} only-deleted-accepted-source-can-reserve-one-recoverable-successor
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            run-id (random-uuid)
            {:keys [acting request attempt config spend-grant provision-grant prompt]} (fixture/plan root run-id {})
            authority (authority-for options)
            launch {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)}
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            source ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant) launch)
            id (:placement/id source)
            lease (:environment/lease (env/acquire! environment acting provision-grant (:placement/request source)))
            binding (worker/bind acting lease spend-grant config attempt)
            checkpoint (candidate binding) receipt (proof checkpoint)
            approved (acceptance/open! environment (fn [requested] (when (= requested checkpoint) receipt)))
            reserve! (fn [authority request attempt launch]
                       ((:reserve-successor! authority) id acting request attempt config (:grant/id provision-grant) (:grant/id spend-grant) launch))]
        (is (:ledger/revision ((:record-placement-lease! authority) id lease binding)))
        (is (= {:placement/absent? true} ((:successor-placement! authority) id)))
        (is (anomaly/anomaly? (reserve! authority request 2 launch)))
        (is (= checkpoint (:checkpoint/candidate ((:record-accepted! approved) checkpoint))))
        (testing "approval cannot authorize concurrent workers"
          (is (anomaly/anomaly? (reserve! authority request 2 launch))))
        (is (true? ((:record-placement-outcome! authority) id :failed)))
        (is (true? (hosted/recover-placement! environment authority ((:supervised-placement! authority) run-id 1))))
        (is (true? (env/placement-deleted? environment acting lease)))
        (testing "wrong logical task or attempt cannot reserve a successor"
          (is (anomaly/anomaly? (reserve! authority (assoc request :environment/task-id (random-uuid)) 2 launch)))
          (is (anomaly/anomaly? (reserve! authority request 3 launch))))
        (let [lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture reservation publication lost" {})
              failed (with-redefs [durability/publish-bytes! (partial lose-publication! ":successor/source-id" lost? outage durability/publish-bytes!)]
                       (reserve! authority request 2 launch))
              _ (is @lost?)
              _ (is (anomaly/anomaly? failed))
              successor (reserve! authority request 2 launch)
              peer (authority-for options)
              successor-id (:placement/id successor)]
          (is (string? successor-id))
          (is (not= id successor-id))
          (is (= 2 (:placement/attempt successor)))
          (is (= id (:placement/predecessor-id successor)))
          (is (= checkpoint (get-in successor [:placement/accepted-checkpoint :checkpoint/candidate])))
          (is (= successor ((:successor-placement! peer) id)))
          (is (= successor (reserve! peer request 2 launch)))
          (is (anomaly/anomaly? (reserve! peer request 2 (assoc launch :prompt "different fixture plan"))))
          (is (= :settled (:placement/state ((:supervised-placement! peer) run-id 1))))
          (is (= {:placement/absent? true} ((:supervised-placement! peer) run-id 2))))))))

(deftest ^{:stratum 1} successor-restore-precedes-launch-and-is-never-repeated-on-resume
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            run-id (random-uuid)
            {:keys [acting request attempt config spend-grant provision-grant prompt] :as original} (fixture/plan root run-id {})
            authority (authority-for options)
            launch-identity {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)}
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            source ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant) launch-identity)
            id (:placement/id source)
            old-lease (:environment/lease (env/acquire! environment acting provision-grant (:placement/request source)))
            old-binding (worker/bind acting old-lease spend-grant config attempt)
            checkpoint (candidate old-binding)
            receipt (proof checkpoint)
            accepted (acceptance/open! environment (fn [requested] (when (= requested checkpoint) receipt)))
            _ (is (:ledger/revision ((:record-placement-lease! authority) id old-lease old-binding)))
            _ (is (= checkpoint (:checkpoint/candidate ((:record-accepted! accepted) checkpoint))))
            _ (is (true? ((:record-placement-outcome! authority) id :failed)))
            _ (is (true? (hosted/recover-placement! environment authority ((:supervised-placement! authority) run-id 1))))
            next-plan (assoc original :attempt 2 :prompt "Continue accepted fixture"
                                      :provision-grant (replacement-grant! root acting provision-grant)
                                      :spend-grant (replacement-grant! root acting spend-grant))
            observed (atom nil) restorations (atom 0) launches (atom 0)
            sessions (atom 0) started (atom nil) handoffs (atom [])
            ports {:read-accepted! (:read-accepted! accepted) :read-checkpoint! (constantly (:checkpoint/workflow checkpoint))
                   :read-artifact-digest! (constantly nil) :read-effects! (fn [_] @observed) :reconcile! (constantly nil)}
            restore! (fn [controller actor lease prepared]
                       (swap! restorations inc)
                       (is (= checkpoint (:continuation/checkpoint prepared)))
                       (env/write-file! controller actor lease "/work/checkpoint.txt" "accepted fixture")
                       (when (= 2 @restorations) (reset! observed nil))
                       (= "accepted fixture" (env/read-file controller actor lease "/work/checkpoint.txt")))
            runtime (assoc options :authority authority :recover-plan! (fn [& _] original)
                                   :continuation-plan! (fn [_ id _ _ _ retained handoff]
                                                         (swap! handoffs conj handoff)
                                                         (is (= run-id id))
                                                         (is (= checkpoint (:checkpoint/candidate retained)))
                                                         next-plan)
                                   :continuation-ports! (fn [_ _] {:ports ports :restore! restore!}))
            recover! #(supervisor/recover! runtime (constantly nil) (partial hosted/recover-placement! environment authority)
                                            (constantly {:fixture/workflow true}) run-id {} {} 1)]
        (with-redefs [launch/start-worker! (fn [_ _ lease successor-id binding _]
                                             (swap! launches inc)
                                             (is (= "accepted fixture" (env/read-file environment acting lease "/work/checkpoint.txt")))
                                             (is (true? ((:launch-recorded? authority) binding)))
                                             (is (string? (:placement/restore-digest ((:successor-placement! authority) id))))
                                             (reset! started {:session binding :lease lease :id successor-id}))
                      session/execute! (fn [_ _ _ _ id _]
                                         (is (= run-id id))
                                         (if (= 1 (swap! sessions inc)) :pending :completed))]
          (let [lost? (atom false)
                outage (anomaly/anomaly :unavailable "fixture successor publication lost" {})]
            (with-redefs [durability/publish-bytes! (partial lose-publication! ":successor/source-id" lost? outage durability/publish-bytes!)]
              (is (= :pending (recover!))))
            (is @lost?))
          (is (= :pending (recover!)))
          (is (= [nil {:placement/lookup-required? true}] @handoffs))
          (is (= [0 0] [@restorations @launches]))
          (reset! observed [])
          (let [lost? (atom false)
                outage (anomaly/anomaly :unavailable "fixture restoration publication lost" {})
                failed (with-redefs [durability/publish-bytes! (partial lose-publication! ":placement/restore-digest" lost? outage durability/publish-bytes!)]
                         (recover!))]
            (is @lost?)
            (is (= :pending failed))
            (is (= [1 0] [@restorations @launches]))
            (is (= :pending (recover!)))
            (is (= [2 0] [@restorations @launches]))
            (reset! observed [])
            (is (= :pending (recover!)))
            (is (= 2 (get-in @started [:session :worker/attempt])))
            (is (> (get-in @started [:session :worker/lease-generation]) (:worker/lease-generation old-binding)))
            (is (not= (:worker/environment-uid old-binding) (get-in @started [:session :worker/environment-uid])))
            (is (= :completed (recover!)))
            (is (= :completed (recover!)))
            (is (= [2 2 2] [@restorations @launches @sessions]))
            (is (= :completed (:placement/outcome ((:successor-placement! authority) id))))
            (is (true? (env/placement-deleted? environment acting (:lease @started))))))))))

(deftest ^{:stratum 1} failed-placement-without-accepted-checkpoint-finishes-original-job
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            run-id (random-uuid)
            {:keys [acting request attempt config spend-grant provision-grant prompt]} (fixture/plan root run-id {})
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            intent ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                    {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)})
            id (:placement/id intent)
            lease (:environment/lease (env/acquire! environment acting provision-grant (:placement/request intent)))
            binding (worker/bind acting lease spend-grant config attempt)
            _ (is (:ledger/revision ((:record-placement-lease! authority) id lease binding)))
            _ (is (true? ((:record-placement-outcome! authority) id :failed)))
            _ (is (true? (hosted/recover-placement! environment authority ((:supervised-placement! authority) run-id 1))))
            runtime (assoc options :authority authority :continuation-plan! (fn [& _] (throw (ex-info "unexpected plan" {}))))]
        (is (nil? ((:continuation-source! authority) id)))
        (is (= :failed (supervisor/recover! runtime (constantly nil) (partial hosted/recover-placement! environment authority)
                                            (constantly {:fixture/workflow true}) run-id {} {} 1)))
        (is (= {:placement/absent? true} ((:successor-placement! authority) id)))))))
