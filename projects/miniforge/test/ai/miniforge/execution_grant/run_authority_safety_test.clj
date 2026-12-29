;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-authority-safety-test
  "Permission, concurrency, and publication scenarios on a real filesystem."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as fixture]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} shared-write-mode
  "A protected directory does not prevent another account editing writable contents."
  "rw-rw----")

(def ^{:stratum 0 :private true} malformed-reason
  "Unpaired UTF-16 must be refused rather than silently replaced during UTF-8 encoding."
  (str (char 0xD800)))

(defn- ^{:stratum 0} interpose-stop! [operate! competing root request budget]
  (when-let [intervention (and (= :compare-and-write (:record/operation request))
                               (first (reset-vals! competing nil)))]
    (is (= (fixture/stopped intervention) (grant/full-stop-run-authority! root intervention))))
  (operate! root request budget))

(defn- ^{:stratum 0} verify-legacy-stop [root]
  (let [id (random-uuid)
        request (fixture/stop-request id)]
    (is (= (fixture/active id) (grant/register-run-authority! root id fixture/now)))
    (let [receipt (native/unbind-for-legacy-test! root id)]
      (is (= (fixture/active id) (grant/read-run-authority root id)))
      (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
      (is (= (fixture/stopped request) (grant/full-stop-run-authority! root request)))
      (is (= (fixture/stopped request) (grant/read-run-authority root id)))
      (is (not (fs/exists? receipt))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-permissions [root]
  (let [id (random-uuid)]
    (grant/register-run-authority! root id fixture/now)
    (Files/setPosixFilePermissions (.toPath (native/state-file root id))
                                   (PosixFilePermissions/fromString shared-write-mode))
    (is (anomaly/anomaly? (grant/read-run-authority root id)))
    (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
    (is (anomaly/anomaly? (grant/full-stop-run-authority! root (fixture/stop-request id))))))

(defn- ^{:stratum 1} verify-printer [root]
  (let [id (random-uuid)
        request (fixture/stop-request id)
        stopped (binding [*print-length* 0 *print-level* 0 *print-dup* true *print-readably* false]
                  (grant/full-stop-run-authority! root request))]
    (is (= (fixture/stopped request) stopped))
    (is (= stopped (grant/read-run-authority root id)))
    (is (anomaly/anomaly? (grant/full-stop-run-authority!
                           root (assoc (fixture/stop-request (random-uuid)) :authority/reason malformed-reason))))))

(defn- ^{:stratum 1} verify-concurrent-stops [root]
  (let [id (random-uuid)
        competing (fixture/stop-request id)
        request (fixture/stop-request id)]
    (is (= (fixture/active id) (grant/register-run-authority! root id fixture/now)))
    (with-redefs [durability/operate-record!
                  (partial interpose-stop! durability/operate-record! (atom competing))]
      (is (= :conflict (:anomaly/type (grant/full-stop-run-authority! root request)))))
    (is (= (fixture/stopped competing) (grant/full-stop-run-authority! root request)))
    (is (= :unauthorized (:anomaly/type (grant/register-run-authority! root id fixture/now))))))

(deftest ^{:stratum 1} test-legacy-authority-can-stop-without-rebinding (native/call-with-root verify-legacy-stop))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} writable-authority-files-refuse (native/call-with-root verify-permissions))

(deftest ^{:stratum 2} serialization-is-lossless-and-printer-independent (native/call-with-root verify-printer))

(deftest ^{:stratum 2} concurrent-stops-preserve-the-first-acknowledged-record (native/call-with-root verify-concurrent-stops))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-authority-safety-test))
