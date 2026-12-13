;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.relative-publication-integration-test
  (:require [ai.miniforge.file-durability.anchored-probe-fixtures :as fixture]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.relative-publication-fixtures :as runtime]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-running-runtime! [{:probe/keys [root retained]} ^Process child ready]
  (let [timeout (:probe/timeout-ms fixture/budget)]
    (is (= runtime/ready-token (deref ready timeout :timeout)))
    (fixture/substitute! root retained)
    (runtime/resume! child)
    (is (.waitFor child timeout TimeUnit/MILLISECONDS))
    (is (zero? (.exitValue child)))
    (is (empty? (fs/list-dir root)))
    (is (empty? (fs/list-dir retained)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-hot-replacement! [parent]
  (let [{:probe/keys [root] :as context} (fixture/context! parent)]
    (runtime/call! root (partial verify-running-runtime! context))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} ^:integration test-publication-and-directory-forcing-stay-relative-after-runtime-startup
  (support/with-root verify-hot-replacement!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.relative-publication-integration-test))
