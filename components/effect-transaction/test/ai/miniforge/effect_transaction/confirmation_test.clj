;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.effect-transaction.confirmation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.effect-transaction.messages :as msg]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.file-durability.interface :as durability]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-fixture [test!]
  (let [dir (.toFile (Files/createTempDirectory "fx-confirm-" (make-array FileAttribute 0)))
        now (Instant/now)
        record {:effect/id (random-uuid) :effect/class :effect/provision :effect/grant-id (random-uuid)
                :effect/proposal {} :effect/state :reconciled :effect/matched? true
                :effect/observed {:receipt 1} :effect/at now :effect/updated-at now}]
    (try (test! (str dir) record)
         (finally (doseq [file (reverse (file-seq dir))] (Files/delete (.toPath file)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} retry-confirmation-of-the-exact-published-effect
  (with-fixture
    (fn [dir record]
      (let [published (store/create! dir record)
            failure (anomaly/anomaly :fault "Cannot confirm" {})]
        (is (= record published))
        (with-redefs [durability/confirm! (constantly failure)]
          (is (anomaly/anomaly? (effect/confirm-unowned! dir published))))
        (is (= published (effect/read-record dir (:effect/id record))))
        (is (= published (effect/confirm-unowned! dir published)))
        (is (anomaly/anomaly? (effect/confirm-unowned! dir (assoc published :effect/matched? false))))
        (is (anomaly/anomaly? (effect/confirm-unowned! dir (assoc published :effect/id (random-uuid)))))
        (is (= published (effect/read-record dir (:effect/id record))))))))

(deftest ^{:stratum 1} refuse-a-change-during-sync
  (with-fixture
    (fn [dir record]
      (let [published (store/create! dir record)
            replacement (assoc-in published [:effect/observed :receipt] 2)
            confirm! durability/confirm!]
        (with-redefs [durability/confirm! (fn [file]
                                            (is (= replacement (store/transition! dir published replacement)))
                                            (confirm! file))]
          (is (anomaly/anomaly? (effect/confirm-unowned! dir published))))
        (is (= replacement (effect/read-record dir (:effect/id record))))))))

(deftest ^{:stratum 1} refuse-owned-or-invalid-records-before-sync
  (with-fixture
    (fn [dir record]
      (let [owned (store/create! dir (assoc record :effect/owner-store-id (random-uuid)))
            calls (atom 0)]
        (is (uuid? (:effect/owner-store-id owned)))
        (is (= {:reason :owned :effect/id (:effect/id record)}
               (:anomaly/data (effect/confirm-unowned! dir record))))
        (with-redefs [durability/confirm! (fn [_] (swap! calls inc))]
          (doseq [value [owned record nil {} (sorted-map "x" 1) (assoc record :effect/id "invalid")]]
            (is (anomaly/anomaly? (effect/confirm-unowned! dir value))))
          (is (zero? @calls)))))))

(deftest ^{:stratum 1} confirm-a-proposal-only-in-an-explicit-directory
  (with-fixture
    (fn [dir record]
      (let [proposed (-> record (assoc :effect/state :proposed) (dissoc :effect/observed :effect/matched?))
            published (store/create! dir proposed)]
        (doseq [path [nil "" "relative" (str dir (char 0))]]
          (is (anomaly/anomaly? (effect/confirm-unowned! path published))))
        (is (= proposed (effect/confirm-unowned! dir published)))))))

(deftest ^{:stratum 1} reject-an-exact-persisted-record-with-an-unknown-state
  (with-fixture
    (fn [dir record]
      (let [invalid (assoc record :effect/state :unrecognized)
            published (store/create! dir invalid)
            expected (effect/read-record dir (:effect/id record))
            calls (atom 0)]
        (is (= invalid published expected))
        (is (not (effect/valid? expected)))
        (with-redefs [durability/confirm! (fn [_] (swap! calls inc))]
          (let [result (effect/confirm-unowned! dir expected)]
            (is (anomaly/anomaly? result))
            (is (= {:reason :invalid-record :effect/id (:effect/id record)} (:anomaly/data result))))
          (is (zero? @calls)))))))

(deftest ^{:stratum 1} explain-refusals-without-returning-private-inputs
  (with-fixture
    (fn [dir record]
      (let [id (:effect/id record)
            other (random-uuid)
            check (fn [path expected reason effect-id]
                    (let [result (effect/confirm-unowned! path expected)]
                      (is (= :anomalies.effect-transaction/unresolved (anomaly/subtype result)))
                      (is (= (msg/t :confirmation/refused) (:anomaly/message result)))
                      (is (= (cond-> {:reason reason} effect-id (assoc :effect/id effect-id))
                             (:anomaly/data result)))))]
        (is (not= "refused" (msg/t :confirmation/refused)))
        (check "private" record :invalid-directory id)
        (check dir (assoc record :effect/id "private") :invalid-expected nil)
        (check dir (assoc record :effect/id other) :missing other)
        (check dir (assoc record :effect/owner-store-id (random-uuid)) :owned id)
        (is (= record (store/create! dir record)))
        (check dir (assoc record :effect/observed {:secret "private"}) :mismatch id)
        (let [failure (anomaly/anomaly :fault "private" {:path dir})]
          (with-redefs [store/read-record (constantly failure)]
            (check dir record :read-failed id))
          (with-redefs [durability/confirm! (constantly failure)]
            (check dir record :confirmation-failed id)))))))
