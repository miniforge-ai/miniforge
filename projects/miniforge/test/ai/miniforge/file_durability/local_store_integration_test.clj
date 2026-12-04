;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.local-store-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary.local-store :as store]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.local-store-fixtures :as fixture]
            [ai.miniforge.file-durability.publication-support :as support]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-profile-refusal! [parent]
  (let [root (fixture/prepared! parent)
        other (if (= :macos-apfs-internal fixture/profile) :linux-block-posix :macos-apfs-internal)]
    (with-redefs [store/observers (fixture/observers fixture/refuse-io!)]
      (is (= :unavailable (:anomaly/type (fixture/observe! :unknown root))))
      (is (= :unavailable (:anomaly/type (fixture/observe! other root)))))
    (is (empty? (fs/list-dir root)))))

(defn- ^{:stratum 0} verify-identity! [parent]
  (let [root (fixture/prepared! parent)
        expected (identity/read-identity root)]
    (with-redefs [store/observers (fixture/observers fixture/evidence)]
      (is (= (assoc expected :storage/root (fs/path root) :storage/backend fixture/profile)
             (fixture/observe! fixture/profile root))))))

(defn- ^{:stratum 0} verify-replacement! [parent]
  (let [root (fixture/prepared! parent)
        retained (fs/path parent fixture/retained-name)]
    (with-redefs [store/observers (fixture/observers (partial fixture/replace! retained))]
      (is (anomaly/anomaly? (fixture/observe! fixture/profile root))))
    (is (fs/exists? retained))))

(defn- ^{:stratum 0} verify-alias! [parent]
  (let [root (fixture/prepared! parent)
        alias (fs/file parent fixture/alias-name)]
    (fs/create-sym-link alias root)
    (with-redefs [store/observers (fixture/observers fixture/refuse-io!)]
      (is (anomaly/anomaly? (fixture/observe! fixture/profile alias))))))

(defn- ^{:stratum 0} verify-native! [parent]
  (let [root (fixture/prepared! parent)
        observed (fixture/observe! :macos-apfs-internal root)]
    (if (= :macos-apfs-internal fixture/profile)
      (do
        (is (= :macos-apfs-internal (:storage/backend observed)))
        (is (= (identity/read-identity root)
               (select-keys observed [:storage/device-number :storage/inode])))
        (is (= (fs/path root) (:storage/root observed))))
      (is (= :unavailable (:anomaly/type observed))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-unsupported-and-foreign-os-profiles-refuse-before-observation
  (support/with-root verify-profile-refusal!))

(deftest ^{:stratum 1 :integration true} test-backend-evidence-is-bound-to-the-canonical-root-identity
  (support/with-root verify-identity!))

(deftest ^{:stratum 1 :integration true} test-replacement-during-native-observation-refuses
  (support/with-root verify-replacement!))

(deftest ^{:stratum 1 :integration true} test-symbolic-root-alias-refuses-before-native-observation
  (support/with-root verify-alias!))

(deftest ^{:stratum 1 :integration true} test-actual-macos-observation-retains-root-device-and-inode
  (support/with-root verify-native!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.local-store-integration-test))
