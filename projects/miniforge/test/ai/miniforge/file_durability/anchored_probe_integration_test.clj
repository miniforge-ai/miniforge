;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.anchored-probe-integration-test
  (:require [ai.miniforge.file-durability.anchored-probe-fixtures :as fixture]
            [ai.miniforge.file-durability.boundary.anchored-probe-process :as process]
            [ai.miniforge.file-durability.publication-support :as support]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-native-proofs! [parent]
  (is (true? (fixture/check! (fixture/context! parent) fixture/budget))))

(defn- ^{:stratum 0} verify-substitution-refusal! [parent]
  (let [{:probe/keys [root retained] :as context} (fixture/context! parent)]
    (fixture/substitute! root retained)
    (is (false? (fixture/check! context fixture/budget)))))

(defn- ^{:stratum 0} verify-host-printer-isolation! [parent]
  (let [context (fixture/context! parent)
        supported (fixture/profile-supported? context)]
    (binding [*print-length* 0 *print-level* 0 *print-dup* true
              *print-readably* false *print-meta* true *print-namespace-maps* true]
      (is (true? (fixture/check! context fixture/budget)))
      (is (= supported (fixture/qualify! context fixture/budget))))))

(defn- ^{:stratum 0} verify-profile! [parent]
  (let [{:probe/keys [root] :as context} (fixture/context! parent)]
    (is (= (fixture/profile-supported? context) (fixture/qualify! context fixture/budget)))
    (is (false? (fixture/qualify-profile! :unsupported context fixture/budget)))
    (is (empty? (fs/list-dir root)))))

(defn- ^{:stratum 0} verify-retained-cwd! [parent]
  (let [{:probe/keys [root retained] :as context} (fixture/context! parent)
        substituted (atom false)
        permit! (partial fixture/substitute-before-permit! root retained substituted process/permit!)]
    (with-redefs-fn {#'process/permit! permit!}
      (fn [] (is (true? (fixture/check! context fixture/budget)))))
    (is @substituted)
    (is (empty? (fs/list-dir retained)))))

(defn- ^{:stratum 0} verify-bounded-cleanup! [parent]
  (let [context (fixture/context! parent)
        held (atom nil)]
    (try+
      (with-redefs [process/start! (partial fixture/idle-child! held)]
        (is (false? (fixture/check! context fixture/short-budget))))
      (is (false? (.isAlive ^Process @held)))
      (finally (fixture/release-child! (:probe/root context) @held)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} ^:integration test-descriptor-bound-process-verifies-publication-and-both-lock-directions
  (support/with-root verify-native-proofs!))

(deftest ^{:stratum 1} ^:integration test-qualification-check-requires-the-explicit-native-backing-profile
  (support/with-root verify-profile!))

(deftest ^{:stratum 1} ^:integration test-replaced-root-is-refused-before-running-probes
  (support/with-root verify-substitution-refusal!))

(deftest ^{:stratum 1} ^:integration test-host-printer-bindings-cannot-change-the-native-request
  (support/with-root verify-host-printer-isolation!))

(deftest ^{:stratum 1} ^:integration test-probe-io-stays-on-the-retained-directory-after-path-replacement
  (support/with-root verify-retained-cwd!))

(deftest ^{:stratum 1} ^:integration test-receipt-timeout-confirms-owned-worker-death
  (support/with-root verify-bounded-cleanup!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.anchored-probe-integration-test))
