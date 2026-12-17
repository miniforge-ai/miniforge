;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.record-guard-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} guard! [handle accept!]
  (durability/with-current-record! handle record/id fixture/budget accept!))

(defn- ^{:stratum 0} reserve! [handle]
  (durability/operate-record! handle (record/request :reserve) fixture/budget))

(defn- ^{:stratum 0} replace! [handle observed]
  (let [request (record/request :compare-and-write
                                {:record/expected (:record/checksum observed)
                                 :record/content (record/content record/replacement)})]
    (durability/operate-record! handle request fixture/budget)))

(defn- ^{:stratum 0} unexpected! [_] (throw (AssertionError.)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} attempt-overlap! [handle observed]
  (is (= :observed (:record/status observed)))
  (is (= (record/content record/original) (:record/content observed)))
  (is (anomaly/anomaly? (guard! handle unexpected!)))
  (is (= :busy (:record/status (replace! handle observed))))
  (is (= :busy (:record/status (reserve! handle))))
  observed)

(defn- ^{:stratum 1} check-refusals! [root]
  (let [handle (qualification/qualify! root)]
    (is (anomaly/anomaly? (guard! handle unexpected!)))
    (is (= :created (:record/status (reserve! handle))))
    (fs/delete (storage/record-file root))
    (is (anomaly/anomaly? (guard! handle unexpected!)))
    (is (= :qualified-root-released (durability/release-qualified-root! handle)))
    (is (anomaly/anomaly? (guard! handle unexpected!)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-launch-owner-excludes-independent-publication-workers
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            created (reserve! handle)
            observed (guard! handle (partial attempt-overlap! handle))]
        (is (= :created (:record/status created)))
        (is (= (:record/checksum created) (:record/checksum observed)))
        (is (= :written (:record/status (replace! handle observed))))
        (is (= (record/content record/replacement) (:record/content (guard! handle identity))))))))

(deftest ^{:stratum 2 :integration true} test-no-callback-for-missing-authority-or-released-root
  (support/with-root check-refusals!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-guard-integration-test))
