;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint-acceptance-test
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.worker-model.checkpoint-continuation-fixture :as fixture]
            [ai.miniforge.worker-model.interface.checkpoint-acceptance :as acceptance]
            [ai.miniforge.worker-model.interface.checkpoints :as checkpoints]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} precise-checkpoint-time
  "A non-millisecond checkpoint timestamp exercises the ledger's lossless Instant codec."
  (java.time.Instant/parse "2026-12-18T00:00:00.123456789Z"))

(def ^{:stratum 0} concurrent-wait-ms
  "Bound a fixture wait if either verifier fails to reach the barrier."
  5000)

(defn- ^{:stratum 0} environment [root]
  (let [pin (select-keys (grant/open-admission-store! root) [:store/id :store/backend :store/lock-domain])]
    (env/create-controller {:provider (env/fake-provider {}) :ledger (env/file-ledger (str root "/leases"))
                            :clock (constantly fixture/now) :emit! (constantly nil) :persist! (constantly nil)
                            :model-grant-directory root :model-authority-pin pin})))

(defn- ^{:stratum 0} refusal? [answer]
  (= :anomalies.worker-model/checkpoint-acceptance-conflict (anomaly/subtype answer)))

(defn- ^{:stratum 0} changed [candidate]
  (assoc-in candidate [:checkpoint/workflow :checkpoint/content-hash] (hash/content-hash :changed)))

(defn- ^{:stratum 0} lose-publication! [target lost? outage publish! tmp bytes place!]
  (cond
    @lost? outage
    (str/includes? (String. ^bytes bytes "UTF-8") target) (do (reset! lost? true) outage)
    :else (publish! tmp bytes place!)))

(defn- ^{:stratum 0} prepare! [world candidate retained]
  (let [{:keys [acting environment source provision request artifacts]} world
        _ (env/release! environment acting source)
        destination (:environment/lease (env/acquire! environment acting provision
                                                      (assoc request :environment/placement-id (hash/content-hash :replacement))))
        fresh (fixture/submission world destination 2 "Continue the accepted checkpoint")
        ports {:environment environment :read-accepted! (:read-accepted! retained)
               :read-checkpoint! (constantly (:checkpoint/workflow candidate))
               :read-artifact-digest! (fn [_ id] (some-> (get @artifacts id) hash/content-hash))
               :read-effects! (constantly []) :reconcile! (constantly nil)}]
    (try
      (checkpoints/prepare-continuation! ports acting candidate fresh)
      (finally (env/release! environment acting destination)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} accepted-checkpoint-publication-is-source-bound-and-reopenable
  (fixture/with-directory
    (fn [root]
      (let [world (fixture/fixture)
            candidate (assoc-in (fixture/source-candidate! world) [:checkpoint/workflow :checkpoint/recorded-at] precise-checkpoint-time)
            source (:checkpoint/source candidate)
            proof (fixture/acceptance-proof candidate)
            verified (atom nil)
            checks (atom 0)
            verify! (fn [requested]
                      (swap! checks inc)
                      (when (= requested candidate) @verified))
            record {:checkpoint/candidate candidate :checkpoint/acceptance proof}
            opened (acceptance/open! (environment root) verify!)]
        (is (= :anomalies.worker-model/authority-unavailable
               (anomaly/subtype (acceptance/open! (:environment world) verify!))))
        (is (nil? ((:read-accepted! opened) source)))
        (is (anomaly/anomaly? ((:record-accepted! opened) candidate)))
        (reset! verified (assoc proof :proof/decision :reject))
        (is (anomaly/anomaly? ((:record-accepted! opened) candidate)))
        (is (nil? ((:read-accepted-checkpoint! opened) source)))
        (reset! verified (assoc proof :proof/run-id (random-uuid)))
        (is (anomaly/anomaly? ((:record-accepted! opened) candidate)))
        (reset! verified (assoc proof :proof/candidate-hash (hash/content-hash :unrelated)))
        (is (anomaly/anomaly? ((:record-accepted! opened) candidate)))
        (reset! verified proof)
        (is (= record ((:record-accepted! opened) candidate)))
        (let [peer (acceptance/open! (environment root) verify!) before @checks]
          (reset! verified nil)
          (is (= record ((:read-accepted-checkpoint! peer) source)))
          (is (= proof ((:read-accepted! peer) source)))
          (is (= record ((:record-accepted! peer) candidate)))
          (testing "different lease or candidate cannot replace or recover retained approval"
            (is (refusal? ((:read-accepted! peer) (assoc source :worker/environment-uid "different-uid"))))
            (is (nil? ((:read-accepted! peer) (assoc source :worker/tenant-id (random-uuid)))))
            (is (refusal? ((:record-accepted! peer) (changed candidate))))
            (is (= before @checks)))
          (let [plan (prepare! world candidate peer)]
            (is (= proof (:continuation/acceptance plan)))
            (is (= candidate (:continuation/checkpoint plan)))))))))

(deftest ^{:stratum 1} interrupted-checkpoint-acceptance-can-only-confirm-identical-evidence
  (doseq [target [":checkpoint/candidate" ":publication/committed-revision"]]
    (fixture/with-directory
      (fn [root]
        (let [world (fixture/fixture)
              candidate (fixture/source-candidate! world)
              other (changed candidate)
              source (:checkpoint/source candidate)
              proof (fixture/acceptance-proof candidate)
              verify! {candidate proof other (fixture/acceptance-proof other)}
              reader (partial get verify!)
              opened (acceptance/open! (environment root) reader)
              record {:checkpoint/candidate candidate :checkpoint/acceptance proof}
              lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture acceptance publication lost" {})
              failed (with-redefs [durability/publish-bytes! (partial lose-publication! target lost? outage durability/publish-bytes!)]
                       ((:record-accepted! opened) candidate))
              peer (acceptance/open! (environment root) reader)]
          (is @lost?)
          (is (anomaly/anomaly? failed))
          (is (anomaly/anomaly? ((:read-accepted! peer) source)))
          (is (anomaly/anomaly? ((:record-accepted! peer) other)))
          (is (= record ((:record-accepted! peer) candidate)))
          (is (= proof ((:read-accepted! (acceptance/open! (environment root) reader)) source)))
          (env/release! (:environment world) (:acting world) (:source world)))))))

(deftest ^{:stratum 1} concurrent-independent-checkpoints-cannot-both-claim-one-attempt
  (fixture/with-directory
    (fn [root]
      (let [world (fixture/fixture)
            candidate (fixture/source-candidate! world)
            other (changed candidate)
            proofs {candidate (fixture/acceptance-proof candidate) other (fixture/acceptance-proof other)}
            arrived (atom 0) both-entered (promise) release (promise)
            verify! (fn [requested]
                      (when (= 2 (swap! arrived inc)) (deliver both-entered true))
                      (when (deref release concurrent-wait-ms false) (get proofs requested)))
            first-store (acceptance/open! (environment root) verify!)
            second-store (acceptance/open! (environment root) verify!)
            a (future ((:record-accepted! first-store) candidate))
            b (future ((:record-accepted! second-store) other))]
        (try
          (is (true? (deref both-entered concurrent-wait-ms false)))
          (finally (deliver release true)))
        (let [answers [(deref a concurrent-wait-ms nil) (deref b concurrent-wait-ms nil)]
              winner ((:read-accepted-checkpoint! first-store) (:checkpoint/source candidate))]
          (is (= 1 (count (filter anomaly/anomaly? answers))))
          (is (some #{winner} answers))
          (is (contains? proofs (:checkpoint/candidate winner))))
        (env/release! (:environment world) (:acting world) (:source world))))))
