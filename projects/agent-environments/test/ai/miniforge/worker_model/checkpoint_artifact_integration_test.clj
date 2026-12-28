;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint-artifact-integration-test
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.worker-model.checkpoint-application-fixture :as fx]
            [ai.miniforge.worker-model.checkpoint-continuation-fixture :as fixture]
            [ai.miniforge.worker-model.interface.checkpoint-acceptance :as acceptance]
            [ai.miniforge.worker-model.interface.checkpoint-application :as application]
            [ai.miniforge.worker-model.interface.checkpoint-artifacts :as artifacts]
            [ai.miniforge.worker-model.interface.checkpoints :as checkpoints]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} only-currently-authorized-accepted-artifact-material-reaches-a-fresh-worker
  (fixture/with-directory
    (fn [root]
      (let [{:keys [world options wrong correct]} (fx/prepared root)
            {:keys [acting environment source provision request spend]} world
            authority (fx/environment root)
            app (application/open! authority options)
            accepted (acceptance/open! authority (:read-checkpoint-proof! app))
            ports {:authorize! (:authorize! options) :read-accepted-checkpoint! (:read-accepted-checkpoint! accepted)
                   :read-artifact-acceptance! (:read-artifact-acceptance! app)}
            id (ffirst (:checkpoint/artifacts correct))
            target (:artifact-target options)
            read! #(artifacts/read! target % acting correct id)]
        (is (= :approve (get-in ((:decide! app) correct) [:application/verdict :assertion/decision])))
        (is (anomaly/anomaly? (read! ports)) "Application approval must be retained as the exact checkpoint acceptance")
        (is (= correct (:checkpoint/candidate ((:record-accepted! accepted) correct))))
        (is (= (get-in correct [:checkpoint/artifacts id]) (:accepted/candidate-hash (read! ports))))
        (testing "unaccepted candidates, foreign scope, revoked labels and different receipts cannot release material"
          (is (anomaly/anomaly? (artifacts/read! target ports acting wrong (ffirst (:checkpoint/artifacts wrong)))))
          (is (anomaly/anomaly? (artifacts/read! target ports (assoc acting :acting/tenant-id (random-uuid)) correct id)))
          (is (anomaly/anomaly? (read! (assoc ports :authorize! (constantly nil)))))
          (let [proof! (:read-artifact-acceptance! ports)]
            (is (anomaly/anomaly? (read! (assoc ports :read-artifact-acceptance!
                                             (fn [c b] (assoc-in (proof! c b) [:acceptance/proof :proof/receipt-id] (random-uuid)))))))))
        (testing "artifact access can be withdrawn during the second checkpoint proof lookup"
          (let [lookups (atom 0) allowed? (atom true)
                read-checkpoint! (:read-accepted-checkpoint! ports) authorize! (:authorize! ports)
                revoked (assoc ports :authorize! (fn [request] (when @allowed? (authorize! request)))
                                     :read-accepted-checkpoint! (fn [source]
                                                                  (let [record (read-checkpoint! source)]
                                                                    (when (= 2 (swap! lookups inc)) (reset! allowed? false))
                                                                    record)))]
            (is (anomaly/anomaly? (read! revoked)))
            (is (= 2 @lookups))))
        (env/release! environment acting source)
        (let [destination (:environment/lease (env/acquire! environment acting provision
                                                           (assoc request :environment/placement-id (hash/content-hash :artifact-successor))))
              fresh (fixture/submission world destination 2 "Continue the accepted fixture")
              continuation-ports {:environment environment :read-accepted! (:read-accepted! accepted)
                                  :read-checkpoint! (:read-checkpoint! options)
                                  :read-artifact-digest! (artifacts/digest-reader target ports acting correct)
                                  :read-effects! (constantly []) :reconcile! (constantly nil)}
              preparation (checkpoints/prepare-continuation! continuation-ports acting correct fresh)
              material (read! ports)
              text (get-in material [:accepted/artifact :artifact/content :candidate/payload :fixture/text])]
          (try
            (is (= fresh (:continuation/submission preparation)))
            (is (= fixture/expected text))
            (env/write-file! environment acting destination fixture/artifact-path text)
            (let [controller (fixture/controller environment)
                  session (worker/start! controller acting spend destination (:continuation/submission preparation))]
              (is (= fixture/expected (env/read-file environment acting destination fixture/artifact-path)))
              (is (= 2 (get-in session [:session/binding :worker/attempt])))
              (is (= :state/completed (:status/state (worker/inspect controller acting session)))))
            (finally (env/release! environment acting destination))))))))
