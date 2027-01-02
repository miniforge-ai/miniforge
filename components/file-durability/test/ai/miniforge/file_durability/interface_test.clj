;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.interface-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.core :as core]
            [ai.miniforge.file-durability.boundary.directory-policy :as directory-policy]
            [ai.miniforge.file-durability.boundary.protected-directory :as directory]
            [ai.miniforge.file-durability.io :as file-io]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]])
  (:import [java.io File IOException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} io-failure [& _] (throw (IOException.)))

(defn- ^{:stratum 0} interrupted [& _] (throw (InterruptedException.)))

(defn- ^{:stratum 0} fatal [& _] (throw (AssertionError.)))

(defn- ^{:stratum 0} future-failure [operation & _]
  @(future (operation)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} opt-in-checks-the-cause-before-decoding-a-structured-failure
  (let [file (File. "unused")
        confirm! #(durability/confirm! file)
        failure (with-redefs [file-io/confirm! io-failure] (confirm!))]
    (is (= :fault (:anomaly/type failure)))
    (doseq [cause [(Error.) (InterruptedException.)]]
      (with-redefs [file-io/confirm! (fn [_] (throw+ failure cause))]
        (is (identical? failure (confirm!)))
        (let [caught (cleanup/on-failure! #(cleanup/preserving-critical confirm!) identity)
              interrupted? (Thread/interrupted)]
          (is (identical? cause caught))
          (is (= (instance? InterruptedException cause) interrupted?)))
        (is (identical? failure (confirm!)))))))

(deftest ^{:stratum 1} invalid-input-never-reaches-filesystem-operations
  (with-redefs [core/write-new-text! fatal
                core/write-temporary-bytes! fatal
                core/publish-bytes! fatal
                core/sync-ancestry! fatal
                core/confirm! fatal
                core/prepare-protected-directory! fatal
                core/resolve-protected-directory fatal
                core/file-protection fatal
                core/filesystem-profile fatal]
    (doseq [file [nil "not-a-file" {}]]
      (doseq [result [(durability/write-new-text! file "text")
                      (durability/write-temporary-bytes! file (byte-array 0))
                      (durability/publish-bytes! file (byte-array 0) identity)
                      (durability/sync-ancestry! file)
                      (durability/confirm! file)
                      (durability/prepare-protected-directory! file)
                      (durability/resolve-protected-directory file)
                      (durability/file-protection file)
                      (durability/filesystem-profile file)]]
        (is (= :invalid-input (:anomaly/type result)))))
    (doseq [operation [durability/prepare-protected-directory!
                       durability/resolve-protected-directory durability/file-protection durability/filesystem-profile]]
      (is (= :invalid-input (:anomaly/type (operation (File. ""))))))
    (doseq [payload [nil 42 []]]
      (is (= :invalid-input (:anomaly/type (durability/write-new-text! (File. "unused") payload))))
      (is (= :invalid-input (:anomaly/type (durability/publish-bytes! (File. "unused") payload identity))))
      (is (= :invalid-input (:anomaly/type (durability/write-temporary-bytes! (File. "unused") payload)))))))

(deftest ^{:stratum 1} filesystem-failures-are-data-at-every-public-operation
  (let [file (File. "unused")]
    (with-redefs [file-io/write-new-text! io-failure
                  file-io/write-temporary-bytes! io-failure
                  file-io/publish-bytes! io-failure
                  file-io/sync-ancestry! io-failure
                  file-io/confirm! io-failure
                  directory/prepare! io-failure
                  directory/existing! io-failure
                  directory-policy/protected-regular-file? io-failure
                  directory-policy/filesystem-profile io-failure]
      (doseq [result [(durability/write-new-text! file "")
                      (durability/write-temporary-bytes! file (byte-array 0))
                      (durability/publish-bytes! file (byte-array 0) identity)
                      (durability/sync-ancestry! file)
                      (durability/confirm! file)
                      (durability/prepare-protected-directory! file)
                      (durability/resolve-protected-directory file)
                      (durability/file-protection file)
                      (durability/filesystem-profile file)]]
        (is (anomaly/anomaly? result))
        (is (= "unused" (get-in result [:anomaly/data :durability/path])))))))

(deftest ^{:stratum 1} interruption-is-preserved-and-fatal-errors-propagate
  (let [file (File. "unused")]
    (doseq [operation [interrupted (partial future-failure interrupted)]]
      (try
        (with-redefs [file-io/confirm! operation]
          (let [result (durability/confirm! file)
                interrupted? (Thread/interrupted)]
            (is (anomaly/anomaly? result))
            (is interrupted?)))
        (finally (Thread/interrupted))))
    (doseq [operation [fatal (partial future-failure fatal)]]
      (with-redefs [file-io/confirm! operation]
        (is (thrown? AssertionError (durability/confirm! file)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.file-durability.interface-test))
