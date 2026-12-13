;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.qualified-root-probe-binding-integration-test
  "Qualification proof must run on the pinned directory, not on whatever the path names."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.anchored-probe-fixtures :as child]
            [ai.miniforge.file-durability.anchored-probe-spec :as spec]
            [ai.miniforge.file-durability.boundary.anchored-probe-process :as process]
            [ai.miniforge.file-durability.boundary.directory-lease :as lease]
            [ai.miniforge.file-durability.boundary.local-store :as store]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as fixtures]
            [ai.miniforge.file-durability.qualification-race-fixtures :as race]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as runtime]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each fixtures/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepared-root [parent]
  (fs/file (durability/prepare-protected-directory! (fs/file (fs/real-path parent) "root"))))

(defn- ^{:stratum 0} qualify-observed! [root observe permits held]
  (with-redefs [store/observe observe
                process/permit! (partial race/count-permit! permits process/permit!)]
    (race/with-pin! held #(durability/qualify-local-root! root fixtures/profile (runtime/require-peer!) fixtures/limits))))

(defn- ^{:stratum 0} qualify-reported! [root status]
  (with-redefs [store/observe fixtures/candidate
                process/start! (partial child/reporting-child! status)]
    (durability/qualify-local-root! root fixtures/profile (fixtures/peer root) fixtures/limits)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-substitution-after-admission! [parent]
  (let [root (prepared-root parent)
        original (fs/path parent "original")
        substitute (fs/path parent "substitute")
        observe (partial race/swap-around-proof! (atom 0) original substitute)
        permits (atom 0)
        held (volatile! nil)
        result (qualify-observed! root observe permits held)]
    (is (anomaly/anomaly? result))
    (is (zero? @permits))
    (is (false? (lease/live? @held)))))

(defn- ^{:stratum 1} verify-retained-root-is-proven! [parent]
  (let [root (prepared-root parent)
        supported (not (anomaly/anomaly? (store/observe fixtures/profile root)))
        permits (atom 0)
        held (volatile! nil)
        result (qualify-observed! root fixtures/candidate permits held)]
    (is (= 1 @permits))
    (is (= supported (not (anomaly/anomaly? result))))
    (is (empty? (fs/list-dir root)))))

(defn- ^{:stratum 1} verify-reported-cleanup! [parent]
  (let [root (prepared-root parent)
        unresolved (qualify-reported! root spec/unresolved-cleanup-status)]
    (is (= :anomalies.file-durability/unreaped-peer (anomaly/subtype unresolved)))
    (is (= {:durability/path (str (fs/real-path root)) :durability/cleanup :unresolved}
           (:anomaly/data unresolved)))
    (is (= :anomalies.file-durability/unqualified-store (anomaly/subtype (qualify-reported! root 1))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-root-replaced-after-admission-and-restored-is-never-qualified
  (support/with-root verify-substitution-after-admission!))

(deftest ^{:stratum 2 :integration true} test-unchanged-root-starts-the-descriptor-bound-proof
  (support/with-root verify-retained-root-is-proven!))

(deftest ^{:stratum 2 :integration true} test-unresolved-child-cleanup-is-not-reported-as-unqualified-storage
  (support/with-root verify-reported-cleanup!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.qualified-root-probe-binding-integration-test))
