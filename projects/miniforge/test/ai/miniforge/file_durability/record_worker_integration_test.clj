;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-worker-integration-test
  (:require [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.boundary.record-protocol :as protocol]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.record-fixtures :as fixture]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.record-storage-fixtures :refer [record-file]]
            [ai.miniforge.file-durability.record-worker-client :as client]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} completed! [root request]
  (let [result (client/call! root request)]
    (is (= 0 (:worker/exit result)))
    (is (:worker/neutral-empty? result))
    (:worker/reply result)))

(defn- ^{:stratum 0} replace-root! [root retained]
  (fs/move root retained)
  (durability/prepare-protected-directory! (fs/file root)))

(deftest ^{:stratum 0 :integration true} test-foreign-path-refuses-before-storage-mutation
  (support/with-root
    (fn [root]
      (let [result (client/call! root (fixture/request :read {:record/id "../foreign"}))]
        (is (= protocol/refused-exit (:worker/exit result)))
        (is (= :refused (get-in result [:worker/reply :record/status])))
        (is (:worker/neutral-empty? result))
        (is (empty? (fs/list-dir root)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-reservation-is-create-only-and-confirmed-on-read
  (support/with-root
    (fn [root]
      (let [created (completed! root (fixture/request :reserve))
            observed (completed! root (fixture/request :read))
            replay (completed! root (fixture/request :reserve {:record/content (fixture/content fixture/replacement)}))]
        (is (= :created (:record/status created)))
        (is (= :observed (:record/status observed) (:record/status replay)))
        (is (= (:record/content created) (:record/content observed) (:record/content replay)))))))

(deftest ^{:stratum 1 :integration true} test-conditional-publication-rejects-stale-content-identity
  (support/with-root
    (fn [root]
      (let [created (completed! root (fixture/request :reserve))
            content (fixture/content fixture/replacement)
            stale (completed! root (fixture/request :compare-and-write {:record/content content}))
            changed (completed! root (fixture/request :compare-and-write
                                                      {:record/content content
                                                       :record/expected (:record/checksum created)}))]
        (is (= :conflict (:record/status stale)))
        (is (= (:record/content created) (:record/content stale)))
        (is (= :written (:record/status changed)))
        (is (= content (:record/content (completed! root (fixture/request :read)))))))))

(deftest ^{:stratum 1 :integration true} test-reserved-without-record-cannot-be-readmitted
  (support/with-root
    (fn [root]
      (durability/prepare-protected-directory! (fs/file (fs/parent (record-file root))))
      (is (= :reserved (:record/status (completed! root (fixture/request :reserve)))))
      (is (not (fs/exists? (record-file root)))))))

(deftest ^{:stratum 1 :integration true} test-unmatched-write-does-not-reserve-an-unused-id
  (support/with-root
    (fn [root]
      (let [expected (:record/checksum (reply/snapshot :observed fixture/original))
            result (completed! root (fixture/request :compare-and-write {:record/expected expected}))]
        (is (= (reply/snapshot :conflict nil) result))
        (is (not (fs/exists? (fs/parent (record-file root)))))
        (is (= :created (:record/status (completed! root (fixture/request :reserve)))))))))

(deftest ^{:stratum 1 :integration true} test-hot-worker-stays-on-the-retained-root
  (support/with-root
    (fn [parent]
      (let [root (durability/prepare-protected-directory! (fs/file parent "candidate"))
            retained (fs/path parent "retained")
            result (client/call! root (fixture/request :reserve) (partial replace-root! root retained))]
        (is (= 0 (:worker/exit result)))
        (is (= :created (get-in result [:worker/reply :record/status])))
        (is (fs/exists? (record-file retained)))
        (is (empty? (fs/list-dir root)))
        (is (:worker/neutral-empty? result))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-worker-integration-test))
