;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.record-guard-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary.record-call :as call]
            [ai.miniforge.file-durability.boundary.record-lock :as lock]
            [ai.miniforge.file-durability.boundary.record-lock-binding :as binding]
            [ai.miniforge.file-durability.core :as core]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [ai.miniforge.file-durability.record-worker-client :as client]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0 :integration true} test-invalid-guards-never-enter-record-operations
  (support/with-root
    (fn [root]
      (let [valid [(qualification/qualify! root) record/id fixture/budget (ref false) identity]
            entered (atom 0)
            invoke! #(apply durability/with-current-record! %)]
        (with-redefs [core/with-current-record! (fn [& _] (swap! entered inc))]
          (doseq [[index value] [[0 root] [1 nil] [2 {}] [3 false] [3 (atom false)]
                                 [3 (ref nil)] [3 (ref :stopped)] [4 nil] [4 :not-a-function]]]
            (is (= :invalid-input (:anomaly/type (invoke! (assoc valid index value))))))
          (doseq [n [nil 0 5 1.5 "4"]]
            (is (= :invalid-input (:anomaly/type (invoke! (assoc-in valid [2 :launch/record-count] n))))))
          (is (zero? @entered))
          (is (= 1 (invoke! valid)))
          (is (= 2 (invoke! (assoc valid 3 (ref true))))))))))

(defn- ^{:stratum 0} guard! [handle accept!]
  (durability/with-current-record! handle record/id fixture/budget (ref false) (fn [reply] (partial accept! reply))))

(defn- ^{:stratum 0} reserve! [handle]
  (durability/operate-record! handle (record/request :reserve) fixture/budget))

(defn- ^{:stratum 0} replacement [observed]
  (record/request :compare-and-write
                  {:record/expected (:record/checksum observed)
                   :record/content (record/content record/replacement)}))

(defn- ^{:stratum 0} race-workers! [snapshot! write-request statuses handle exchange! id]
  (let [observed (snapshot! exchange! id)
        written (call/operate! handle write-request fixture/budget)]
    (reset! statuses (mapv :record/status [observed written]))
    observed))

(defn- ^{:stratum 0} unexpected! [_] (throw (AssertionError.)))

(defn- ^{:stratum 0} with-substitute! [path action]
  (let [saved (fs/path (fs/parent path) "saved.lock")]
    (fs/move path saved)
    (try
      (fs/copy saved path {:copy-attributes true})
      (action)
      (finally (fs/move saved path {:replace-existing true})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-private-snapshot! [root]
  (let [handle (qualification/qualify! root)
        request (assoc (record/request :read) :record/operation :snapshot)
        original (reserve! handle)
        write (assoc (replacement original) :record/operation :snapshot)]
    (is (= :created (:record/status original)))
    (is (= :invalid-input (:anomaly/type (durability/operate-record! handle request fixture/budget))))
    (is (= :refused (get-in (client/call! root write) [:worker/reply :record/status])))
    (is (= (:record/checksum original) (:record/checksum (guard! handle identity))))))

(defn- ^{:stratum 1} check-lost-owner! [root]
  (let [handle (qualification/qualify! root)
        entered (promise)
        sent (promise)
        prepare! (fn [_]
                   (with-open [_channel (lock/open-launch! (storage/lock-file root))]
                     (deliver entered true))
                   (partial deliver sent true))]
    (is (= :created (:record/status (reserve! handle))))
    (is (anomaly/anomaly? (durability/with-current-record! handle record/id fixture/budget (ref false) prepare!)))
    (is (realized? entered))
    (is (not (realized? sent)))
    (is (= :observed (:record/status (guard! handle identity))))))

(defn- ^{:stratum 1} attempt-overlap! [_root handle observed]
  (is (= :observed (:record/status observed)))
  (is (= (record/content record/original) (:record/content observed)))
  (is (anomaly/anomaly? (guard! handle unexpected!)))
  (is (= :busy (:record/status (durability/operate-record! handle (replacement observed) fixture/budget))))
  (is (= :busy (:record/status (reserve! handle))))
  observed)

(defn- ^{:stratum 1} attempt-alias! [root handle observed]
  (let [other (str (random-uuid))
        original (storage/lock-file root)
        alias (storage/lock-file root other)
        opened (promise)
        open! lock/open-launch!]
    (fs/move original alias)
    (try
      (with-redefs [lock/open-launch! (fn [path] (deliver opened true) (open! path))]
        (is (anomaly/anomaly? (durability/with-current-record! handle other fixture/budget (ref false) unexpected!))))
      (finally (fs/move alias original)))
    (is (not (realized? opened)))
    (is (= :busy (:record/status (durability/operate-record! handle (replacement observed) fixture/budget))))
    observed))

(defn- ^{:stratum 1} check-refusals! [root]
  (let [handle (qualification/qualify! root)]
    (is (anomaly/anomaly? (guard! handle unexpected!)))
    (is (= :created (:record/status (reserve! handle))))
    (fs/delete (storage/record-file root))
    (is (anomaly/anomaly? (guard! handle unexpected!)))
    (is (= :qualified-root-released (durability/release-qualified-root! handle)))
    (is (anomaly/anomaly? (guard! handle unexpected!)))))

(deftest ^{:stratum 1 :integration true} test-a-missing-binding-cannot-be-inferred-from-the-current-lock
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            receipt (binding/receipt-file (storage/lock-file root))]
        (is (= :created (:record/status (reserve! handle))))
        (fs/move receipt (fs/path root "prior-receipt"))
        (is (= :refused (:record/status (reserve! handle))))
        (let [observed (durability/operate-record! handle (record/request :read) fixture/budget)]
          (is (= :observed (:record/status observed)))
          (is (= :written (:record/status (durability/operate-record! handle (replacement observed) fixture/budget)))))
        (is (anomaly/anomaly? (guard! handle unexpected!)))
        (is (not (fs/exists? receipt)))))))

(deftest ^{:stratum 1 :integration true} test-restored-path-does-not-prove-descriptor-ownership
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            open! lock/open-launch!]
        (is (= :created (:record/status (reserve! handle))))
        (with-redefs [lock/open-launch! (fn [path] (with-substitute! path (partial open! path)))]
          (is (anomaly/anomaly? (guard! handle unexpected!))))
        (is (= :observed (:record/status (guard! handle identity))))))))

(deftest ^{:stratum 1 :integration true} test-replacement-lock-never-admits-a-publisher-during-launch
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            original (reserve! handle)
            outcomes (atom nil)
            run! (partial race-workers! call/snapshot! (replacement original) outcomes handle)]
        (is (= :created (:record/status original)))
        (with-redefs [call/snapshot! (fn [exchange! id]
                                       (with-substitute! (storage/lock-file root) (partial run! exchange! id)))]
          (is (anomaly/anomaly? (guard! handle unexpected!))))
        (is (= [:refused :refused] @outcomes))
        (is (= (:record/checksum original) (:record/checksum (guard! handle identity))))))))

(defn- ^{:stratum 1} check-exclusion! [attempt! root]
  (let [handle (qualification/qualify! root)
        created (reserve! handle)
        observed (guard! handle (partial attempt! root handle))]
    (is (= :created (:record/status created)))
    (is (= (:record/checksum created) (:record/checksum observed)))
    (is (= :written (:record/status (durability/operate-record! handle (replacement observed) fixture/budget))))
    (is (= (record/content record/replacement) (:record/content (guard! handle identity))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-snapshot-is-private-and-cannot-be-used-to-publish
  (support/with-root check-private-snapshot!))

(deftest ^{:stratum 2 :integration true} test-recheck-ownership-after-preparation
  (support/with-root check-lost-owner!))

(deftest ^{:stratum 2 :integration true} test-launch-owner-excludes-independent-publication-workers
  (support/with-root (partial check-exclusion! attempt-overlap!)))

(deftest ^{:stratum 2 :integration true} test-no-callback-for-missing-authority-or-released-root
  (support/with-root check-refusals!))

(deftest ^{:stratum 2 :integration true} test-another-run-cannot-close-the-launch-owners-descriptor
  (support/with-root (partial check-exclusion! attempt-alias!)))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-guard-integration-test))
