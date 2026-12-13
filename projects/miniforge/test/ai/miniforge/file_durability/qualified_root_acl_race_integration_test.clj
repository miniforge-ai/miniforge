;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.qualified-root-acl-race-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary.directory-lease :as lease]
            [ai.miniforge.file-durability.boundary.macos-acl :as acl]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as fixtures]
            [ai.miniforge.file-durability.qualification-race-fixtures :as race]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each fixtures/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-resolution! [parent]
  (let [root (fs/file parent "root")
        handle (fixtures/qualify! root)
        ready (atom true)
        moved (atom false)
        previous (fs/path parent "original")
        query! (partial race/replace-after-query! ready moved previous acl/check!)]
    (with-redefs [acl/check! query!]
      (is (anomaly/anomaly? (durability/resolve-qualified-root handle))))
    (is @moved)))

(defn- ^{:stratum 0} verify-issuance! [parent]
  (let [root (fs/file parent "root")
        ready (atom false)
        moved (atom false)
        held (volatile! nil)
        previous (fs/path parent "original")
        query! (partial race/replace-after-query! ready moved previous acl/check!)
        proof (partial race/mark-proof! ready)]
    (with-redefs [acl/check! query!]
      (let [actual (race/with-pin! held #(fixtures/qualify! root proof))]
        (is (anomaly/anomaly? actual))
        (is (false? (lease/live? @held)))))
    (is @moved)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-acl-query-replacement-refuses-root-resolution
  (support/with-root verify-resolution!))

(deftest ^{:stratum 1 :integration true} test-acl-query-replacement-refuses-issuance-and-releases-the-pin
  (support/with-root verify-issuance!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.qualified-root-acl-race-integration-test))
