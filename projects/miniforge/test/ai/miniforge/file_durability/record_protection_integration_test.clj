;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-protection-integration-test
  (:require [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.boundary.record-protocol :as protocol]
            [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.boundary.record-lock :as lock]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.record-fixtures :as fixture]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [ai.miniforge.file-durability.record-worker-client :as client]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.channels FileChannel]
           [java.nio.file Files LinkOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unsafe-mode "rw-rw-rw-")

(defn- ^{:stratum 0} hardlinked! [target]
  (Files/createLink (fs/path (str target ".alias")) (fs/path target)))

(defn- ^{:stratum 0} symlinked! [target]
  (let [retained (fs/path (str target ".retained"))]
    (fs/move target retained)
    (fs/create-sym-link target retained)))

(deftest ^{:stratum 0 :integration true} test-lock-refuses-a-named-pipe-without-a-reader
  (support/with-root
    (fn [root]
      (durability/prepare-protected-directory! (fs/file root layout/records-directory))
      (process/shell "mkfifo" (str (storage/lock-file root)))
      (let [result (client/call! root (fixture/request :reserve))]
        (is (= protocol/refused-exit (:worker/exit result)))
        (is (= :refused (get-in result [:worker/reply :record/status])))))))

(defn- ^{:stratum 0} refused-read! [root tamper!]
  (is (= 0 (:worker/exit (client/call! root (fixture/request :reserve)))))
  (tamper! (storage/record-file root))
  (let [result (client/call! root (fixture/request :read))]
    (is (= protocol/refused-exit (:worker/exit result)))
    (is (= :refused (get-in result [:worker/reply :record/status])))))

(deftest ^{:stratum 0 :integration true} test-held-file-channel-lock-excludes-the-record-worker
  (support/with-root
    (fn [root]
      (durability/prepare-protected-directory! (fs/file root layout/records-directory))
      (let [target (storage/lock-file root)]
        (Files/createFile target file/private-file-attributes)
        (with-open [channel (FileChannel/open target #{StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS}
                                              (make-array FileAttribute 0))
                    _held ^java.lang.AutoCloseable (.lock channel)]
          (let [result (client/call! root (fixture/request :reserve))]
            (is (= 0 (:worker/exit result)))
            (is (= :busy (get-in result [:worker/reply :record/status])))
            (is (not (fs/exists? (storage/record-file root))))))))))

(defn- ^{:stratum 0} check-ownership! [root]
  (is (= :created (get-in (client/call! root (fixture/request :reserve)) [:worker/reply :record/status])))
  (let [path (storage/lock-file root)
        retained (fs/path root "original.lock")
        observed (identity/read-identity path)]
    (with-open [channel (FileChannel/open path #{StandardOpenOption/WRITE} (make-array FileAttribute 0))]
      (is (not (lock/owns-file? path observed)))
      (with-open [_short ^java.lang.AutoCloseable (.tryLock channel 0 1 false)]
        (is (not (lock/owns-file? path observed))))
      (with-open [_whole ^java.lang.AutoCloseable (.tryLock channel)]
        (is (lock/owns-file? path observed))
        (fs/move path retained)
        (fs/copy retained path {:copy-attributes true})
        (is (not (lock/owns-file? path observed)))
        (is (= :refused (get-in (client/call! root (fixture/request :read)) [:worker/reply :record/status])))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-prove-whole-file-ownership-on-the-original-inode
  (support/with-root check-ownership!))

(defn- ^{:stratum 1} writable! [target]
  (fs/set-posix-file-permissions target unsafe-mode))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-record-read-rejects-unsafe-mode-symlinks-and-hardlinks
  (doseq [tamper! [writable! symlinked! hardlinked!]]
    (support/with-root (fn [root] (refused-read! root tamper!)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-protection-integration-test))
