;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint-application-integration-test
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.worker-model.checkpoint-continuation-fixture :as fixture]
            [ai.miniforge.worker-model.checkpoint-application-fixture :as fx]
            [ai.miniforge.worker-model.interface.checkpoint-acceptance :as acceptance]
            [ai.miniforge.worker-model.interface.checkpoint-application :as app]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} independently-checked-immutable-artifacts-produce-retained-acceptance
  (fixture/with-directory
    (fn [root]
      (let [{:keys [world options wrong correct]} (fx/prepared root)
            environment (fx/environment root)
            assertion-count (atom 0)
            options (assoc options :assert! (fn [material] (swap! assertion-count inc) (fx/assert-material! material)))
            application (app/open! environment options)
            checkpoint (acceptance/open! environment (:read-checkpoint-proof! application))]
        (testing "completed native output cannot grant acceptance after a failed assertion"
          (is (= :reject (get-in ((:decide! application) wrong) [:application/verdict :assertion/decision])))
          (is (anomaly/anomaly? ((:record-accepted! checkpoint) wrong)))
          (is (nil? ((:read-artifact-acceptance! application) wrong (fx/artifact-binding wrong)))))
        (testing "source provenance, labels, and precise immutable record digest all precede the assertion"
          (is (anomaly/anomaly? ((:decide! (app/open! environment (assoc options :authorize-checkpoint! (constantly nil)))) correct)))
          (is (anomaly/anomaly? ((:decide! (app/open! environment (assoc options :source-owned? (constantly false)))) correct)))
          (is (anomaly/anomaly? ((:decide! (app/open! environment (assoc options :authorize! (constantly nil)))) correct)))
          (let [authorize! (:authorize! options)
                wrong-labels (fn [request] (assoc (authorize! request) :access/allowed-labels #{}))]
            (is (anomaly/anomaly? ((:decide! (app/open! environment (assoc options :authorize! wrong-labels))) correct))))
          (let [changed (assoc correct :checkpoint/artifacts (update-vals (:checkpoint/artifacts correct) (constantly (hash/content-hash :different))))]
            (is (anomaly/anomaly? ((:decide! application) changed))))
          (is (= 1 @assertion-count)))
        (let [receipt ((:decide! application) correct)
              proof ((:read-checkpoint-proof! application) correct)
              remembered ((:record-accepted! checkpoint) correct)
              peer (app/open! (fx/environment root) (assoc options :assert! (constantly nil)))
              artifact-binding (fx/artifact-binding correct)
              artifact-proof ((:read-artifact-acceptance! peer) correct artifact-binding)]
          (is (= :approve (get-in receipt [:application/verdict :assertion/decision])))
          (is (= (hash/content-hash correct) (:proof/candidate-hash proof)))
          (is (= correct (:checkpoint/candidate remembered)))
          (is (= receipt ((:decide! peer) correct)))
          (is (= proof ((:read-checkpoint-proof! peer) correct)))
          (is (anomaly/anomaly? ((:read-checkpoint-proof!
                                  (app/open! environment (assoc options :authorize-checkpoint! (constantly "changed-policy")))) correct)))
          (is (= artifact-binding (:acceptance/binding artifact-proof)))
          (is (= (:proof/candidate-hash artifact-binding) (get-in artifact-proof [:acceptance/proof :proof/candidate-hash])))
          (is (= (:proof/receipt-id proof) (get-in artifact-proof [:acceptance/proof :proof/receipt-id])))
          (is (nil? ((:read-artifact-acceptance! peer) correct (assoc artifact-binding :proof/policy-revision "different"))))
          (is (nil? ((:read-artifact-acceptance! peer) correct (assoc artifact-binding :artifact/id (random-uuid)))))
          (is (= 2 @assertion-count)))
        (env/release! (:environment world) (:acting world) (:source world))))))

(deftest ^{:stratum 0} material-authority-is-rechecked-and-acceptance-publication-reconciled
  (fixture/with-directory
    (fn [root]
      (let [{:keys [world options correct]} (fx/prepared root)
            environment (fx/environment root)
            current? (atom true)
            authorize! (:authorize! options)
            revoked (assoc options :authorize! (fn [request] (when @current? (authorize! request)))
                           :assert! (fn [material] (reset! current? false) (fx/assert-material! material)))
            application (app/open! environment options)]
        (is (anomaly/anomaly? ((:decide! (app/open! environment revoked)) correct)))
        (is (nil? ((:read-checkpoint-proof! application) correct)))
        (let [original durability/publish-bytes!
              lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture receipt publication unavailable" {})
              failure (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                                (cond
                                                                  @lost? outage
                                                                  (str/includes? (String. ^bytes bytes "UTF-8") ":publication/committed-revision")
                                                                  (do (reset! lost? true) outage)
                                                                  :else (original tmp bytes place!)))]
                        ((:decide! application) correct))
              peer (app/open! (fx/environment root) options)]
          (is @lost?)
          (is (anomaly/anomaly? failure))
          (is (anomaly/anomaly? ((:read-checkpoint-proof! peer) correct)))
          (is (= :approve (get-in ((:decide! peer) correct) [:application/verdict :assertion/decision])))
          (is (= :approve (:proof/decision ((:read-checkpoint-proof! peer) correct)))))
        (env/release! (:environment world) (:acting world) (:source world))))))

(deftest ^{:stratum 0} readable-but-unconfirmed-artifact-cannot-be-approved
  (fixture/with-directory
    (fn [root]
      (let [{:keys [world options correct]} (fx/prepared root)
            id (ffirst (:checkpoint/artifacts correct))
            value (artifact/read-published (:artifact-target options) id)
            confirmed? (atom false) records (atom {}) assertions (atom 0)
            outage (anomaly/anomaly :unavailable "fixture artifact durability barrier unavailable" {})
            target (reify storage/PublicationStorage
                     (create-record! [_ id data]
                       (let [[previous _] (swap-vals! records #(if (contains? % id) % (assoc % id data)))]
                         (if @confirmed? (if (contains? previous id) :exists :created) outage)))
                     (read-record [_ id] (get @records id))
                     (record-ids [_] (vec (keys @records))))
            application (app/open! (fx/environment root)
                                   (assoc options :artifact-target target
                                          :assert! (fn [material] (swap! assertions inc) (fx/assert-material! material))))]
        (is (anomaly/anomaly? (artifact/publish! target value)))
        (is (= value (artifact/read-published target id)))
        (is (anomaly/anomaly? ((:decide! application) correct)))
        (is (nil? ((:read-checkpoint-proof! application) correct)))
        (is (zero? @assertions))
        (reset! confirmed? true)
        (is (= :approve (get-in ((:decide! application) correct) [:application/verdict :assertion/decision])))
        (is (= 1 @assertions))
        (env/release! (:environment world) (:acting world) (:source world))))))

(deftest ^{:stratum 0} artifact-authorization-is-rechecked-after-publication-confirmation
  (fixture/with-directory
    (fn [root]
      (let [{:keys [world options correct]} (fx/prepared root)
            environment (fx/environment root)
            publish! artifact/publish! authorize! (:authorize! options)
            publications (atom 0) allowed? (atom true)
            application (app/open! environment (assoc options :authorize! (fn [request] (when @allowed? (authorize! request)))))]
        (with-redefs [artifact/publish! (fn [target record]
                                          (let [answer (publish! target record)]
                                            (when (= 2 (swap! publications inc)) (reset! allowed? false))
                                            answer))]
          (is (anomaly/anomaly? ((:decide! application) correct))))
        (is (= 2 @publications))
        (is (nil? ((:read-checkpoint-proof! application) correct)))
        (reset! allowed? true)
        (is (= :approve (get-in ((:decide! application) correct) [:application/verdict :assertion/decision])))
        (env/release! (:environment world) (:acting world) (:source world))))))
