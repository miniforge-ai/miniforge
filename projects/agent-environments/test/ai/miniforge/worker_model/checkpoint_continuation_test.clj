;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint-continuation-test
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.java.io :as io]
            [ai.miniforge.worker-model.checkpoint-continuation-fixture :as f]
            [ai.miniforge.worker-model.interface.checkpoints :as checkpoint]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} accepted-portable-state-reaches-a-fresh-fake-worker
  (f/with-directory
    (fn [root]
      (let [{:keys [acting environment source provision request spend artifacts] :as f} (f/fixture)
            candidate (f/source-candidate! f)
            id (ffirst (:checkpoint/artifacts candidate))
            accepted (atom nil)
            proof (f/acceptance-proof candidate)
            observed (atom nil)
            owner (grant/open-admission-store! root)
            dir (grant/model-effect-directory owner)
            tx (f/unknown-effect! owner acting (:checkpoint/source candidate))
            probes (atom 0)
            ports {:environment environment :read-accepted! (fn [binding] (when (= binding (:checkpoint/source candidate)) @accepted))
                   :read-checkpoint! (constantly (:checkpoint/workflow candidate))
                   :read-artifact-digest! (fn [binding id]
                                            (when (= binding (:checkpoint/source candidate))
                                              (some-> (get @artifacts id) hash/content-hash)))
                   :read-effects! (fn [_] (effect/list-records dir))
                   :reconcile! (fn [id] (effect/reconcile-owned! owner id (fn [_] (swap! probes inc) @observed) f/now))}
            _ (env/release! environment acting source)
            destination (:environment/lease (env/acquire! environment acting provision
                                                         (assoc request :environment/placement-id (hash/content-hash :destination))))
            fresh (f/submission f destination 2 "Continue from accepted fixture")
            prepare (partial checkpoint/prepare-continuation! ports acting candidate fresh)]
        (is (= :unknown-outcome (:effect/state tx)))
        (is (= :anomalies.worker-model/checkpoint-unaccepted (anomaly/subtype (prepare))))
        (reset! accepted (assoc proof :proof/decision :reject))
        (is (= :anomalies.worker-model/checkpoint-unaccepted (anomaly/subtype (prepare))))
        (reset! accepted proof)
        (is (anomaly/anomaly? (prepare)) "An unanswered effect cannot be skipped")
        (is (= :anomalies.worker-model/checkpoint-effects-unsettled
               (anomaly/subtype (checkpoint/prepare-continuation!
                                 (assoc ports :reconcile! (constantly (assoc tx :effect/state :reconciled)))
                                 acting candidate fresh)))
            "A reported reconciliation without a durable settlement cannot pass")
        (is (= :unknown-outcome (:effect/state (effect/read-record dir (:effect/id tx)))))
        (let [inventory (atom [[tx] []])
              dropped (assoc ports :read-effects! (fn [_] (let [read (first @inventory)] (swap! inventory rest) read))
                                   :reconcile! (constantly (assoc tx :effect/state :reconciled)))]
          (is (= :anomalies.worker-model/checkpoint-effects-unsettled
                 (anomaly/subtype (checkpoint/prepare-continuation! dropped acting candidate fresh)))
              "A missing effect on reread cannot count as settled"))
        (reset! observed {:effect/observed {:fixture/result :confirmed} :effect/matched? true})
        (testing "terminal bytes do not establish owner-confirmed durability after a failed publication"
          (let [real-confirm! durability/confirm!
                effect-file (str (:effect/id tx) ".edn")
                refusal (anomaly/anomaly :unavailable "fixture confirmation failed" {})
                before @probes]
            (with-redefs [durability/confirm! (fn [file]
                                               (if (= effect-file (.getName (io/file file))) refusal (real-confirm! file)))]
              (is (= refusal (prepare)))
              (is (= :reconciled (:effect/state (effect/read-record dir (:effect/id tx)))))
              (is (= refusal (prepare)))
              (is (= (inc before) @probes)))))
        (let [plan (prepare) new-worker (f/controller environment)]
          (is (= #{(:effect/id tx)} (:continuation/effect-ids plan)))
          (is (= :reconciled (:effect/state (effect/read-record dir (:effect/id tx)))))
          (let [proofs (atom [proof (assoc proof :proof/receipt-id (random-uuid))])
                changed (assoc ports :read-accepted! (fn [_] (let [read (first @proofs)] (swap! proofs rest) read)))]
            (is (= :anomalies.worker-model/checkpoint-unaccepted
                   (anomaly/subtype (checkpoint/prepare-continuation! changed acting candidate fresh)))))
          (is (= fresh (:continuation/submission plan)))
          (is (= proof (:continuation/acceptance plan)))
          (testing "restore only the independently checked artifact before a new start"
            (is (= (get-in plan [:continuation/checkpoint :checkpoint/artifacts id]) (hash/content-hash (get @artifacts id))))
            (env/write-file! environment acting destination (:destination (get @artifacts id)) (:content (get @artifacts id)))
            (let [session (worker/start! new-worker acting spend destination (:continuation/submission plan))]
              (is (= f/expected (env/read-file environment acting destination f/artifact-path)))
              (is (= 2 (get-in session [:session/binding :worker/attempt])))
              (is (= 1 (:session/turn session)))
              (is (= :state/completed (:status/state (worker/inspect new-worker acting session)))))))
        (testing "the accepted digest, material and destination may not be substituted"
          (is (anomaly/anomaly? (checkpoint/prepare-continuation! ports acting candidate (f/submission f destination 1 "retry"))))
          (is (= :anomalies.worker-model/checkpoint-binding-mismatch
                 (anomaly/subtype (checkpoint/prepare-continuation! ports (assoc acting :acting/tenant-id (random-uuid)) candidate fresh))))
          (is (= :anomalies.worker-model/checkpoint-material-mismatch
                 (anomaly/subtype (checkpoint/prepare-continuation! (assoc ports :read-checkpoint! (constantly nil)) acting candidate fresh))))
          (is (= :anomalies.worker-model/checkpoint-effects-unsettled
                 (anomaly/subtype (checkpoint/prepare-continuation! (assoc ports :read-effects! (constantly nil)) acting candidate fresh))))
          (is (anomaly/anomaly? (checkpoint/prepare-continuation! ports acting candidate (f/submission f source 2 "same lease"))))
          (is (anomaly/anomaly? (checkpoint/prepare-continuation! ports acting (assoc candidate :checkpoint/artifacts {}) fresh)))
          (swap! artifacts assoc-in [id :content] "different content")
          (is (= :anomalies.worker-model/checkpoint-material-mismatch (anomaly/subtype (prepare)))))
        (env/release! environment acting destination)))))

(deftest ^{:stratum 0} source-deletion-is-required-before-effect-reconciliation
  (let [{:keys [acting environment source] :as f} (f/fixture)
        candidate (f/source-candidate! f)
        unattached (assoc source :lease/environment-uid "unattached-destination"
                                 :lease/generation (inc (:lease/generation source)))
        fresh (f/submission f unattached 2 "Continue")
        calls (atom [])
        ports {:environment environment :read-accepted! (constantly (f/acceptance-proof candidate))
               :read-checkpoint! (constantly (:checkpoint/workflow candidate))
               :read-artifact-digest! (constantly nil)
               :read-effects! (fn [_] (swap! calls conj :read) [])
               :reconcile! (fn [_] (swap! calls conj :reconcile))}]
    (is (= :anomalies.worker-model/checkpoint-source-live
           (anomaly/subtype (checkpoint/prepare-continuation! ports acting candidate fresh))))
    (is (empty? @calls))
    (env/release! environment acting source)))
