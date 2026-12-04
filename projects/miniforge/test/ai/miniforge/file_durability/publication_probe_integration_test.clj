;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.publication-probe-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.ancestry :as ancestry]
            [ai.miniforge.file-durability.boundary.atomic-publication :as atomic]
            [ai.miniforge.file-durability.boundary.directory-policy :as policy]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]])
  (:import [java.io IOException]
           [java.nio.file FileAlreadyExistsException Files]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fail-sync! [_] (throw (IOException.)))

(defn- ^{:stratum 0} ignore-replacement! [_ destination] destination)

(defn- ^{:stratum 0} overwrite-from-distinct-source! [link! ^java.io.File candidate ^java.io.File destination]
  (when (and (.exists destination) (not (Files/isSameFile (.toPath candidate) (.toPath destination))))
    (Files/delete (.toPath destination)))
  (link! candidate destination))

(defn- ^{:stratum 0} reject-temp-workspace! [& _] (throw (AssertionError.)))

(defn- ^{:stratum 0} destructive-collision! [link! candidate destination]
  (when (Files/deleteIfExists (.toPath ^java.io.File destination))
    (throw (FileAlreadyExistsException. (str destination))))
  (link! candidate destination))

(defn- ^{:stratum 0} probe-and-check-cleanup! [root]
  (let [result (durability/verify-publication! root)]
    (is (empty? (fs/list-dir root)))
    result))

(defn- ^{:stratum 0} verify-missing-root! [root]
  (let [missing (.toFile (fs/path root (str (random-uuid))))]
    (is (anomaly/anomaly? (durability/verify-publication! missing)))
    (is (not (fs/exists? missing)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-forced-publication! [root]
  (let [result (probe-and-check-cleanup! root)]
    (if (support/posix? root)
      (is (= :publication-verified result))
      (is (anomaly/anomaly? result)))))

(defn- ^{:stratum 1} verify-failed-sync! [root]
  (with-redefs [ancestry/absolute-publication! fail-sync!]
    (is (anomaly/anomaly? (probe-and-check-cleanup! root)))))

(defn- ^{:stratum 1} verify-retained-candidate! [root]
  (with-redefs [atomic/replace! ignore-replacement!]
    (is (anomaly/anomaly? (probe-and-check-cleanup! root)))))

(defn- ^{:stratum 1} verify-link-collision! [root]
  (when (support/posix? root)
    (with-redefs [atomic/link! (partial overwrite-from-distinct-source! atomic/link!)]
      (let [result (probe-and-check-cleanup! root)]
        (is (anomaly/anomaly? result))
        (is (str/includes? (str (:anomaly/message result)) (str (fs/real-path root))))))))

(defn- ^{:stratum 1} verify-destructive-collision! [root]
  (with-redefs [atomic/link! (partial destructive-collision! atomic/link!)]
    (is (anomaly/anomaly? (probe-and-check-cleanup! root)))))

(defn- ^{:stratum 1} verify-unsupported-provider! [root]
  (with-redefs [policy/filesystem-profile (constantly :native-defaults)
                fs/create-temp-dir reject-temp-workspace!]
    (is (anomaly/anomaly? (probe-and-check-cleanup! root)))))

(deftest ^{:stratum 1} ^:integration test-missing-root-is-not-created
  (support/with-root verify-missing-root!))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} ^:integration test-forced-publication-uses-a-disposable-protected-directory
  (support/with-root verify-forced-publication!))

(deftest ^{:stratum 2} ^:integration test-failed-directory-sync-cannot-verify-publication
  (support/with-root verify-failed-sync!))

(deftest ^{:stratum 2} ^:integration test-a-provider-that-retains-the-candidate-cannot-verify-publication
  (support/with-root verify-retained-candidate!))

(deftest ^{:stratum 2} ^:integration test-a-provider-that-allows-a-link-collision-cannot-verify-publication
  (support/with-root verify-link-collision!))

(deftest ^{:stratum 2} ^:integration test-a-collision-must-preserve-the-existing-destination
  (support/with-root verify-destructive-collision!))

(deftest ^{:stratum 2} ^:integration test-unsupported-native-providers-never-create-a-probe-directory
  (support/with-root verify-unsupported-provider!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.publication-probe-integration-test))
