;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns storage-guard-check
  "Run real publication races without treating runner storage as a qualified deployment."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [storage-peer-runtime :as peer])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} runner
  (pr-str
   '(do
      (require 'clojure.test '[task-messages :as msg]
               'ai.miniforge.file-durability.runtime-peer-fixtures)
      (try
        (ai.miniforge.file-durability.runtime-peer-fixtures/require-peer!)
        (let [os (System/getProperty "os.name")
              arch (System/getProperty "os.arch")]
          (println os arch)
          (when (and (= "ARM64" (System/getenv "RUNNER_ARCH")) (not (#{"aarch64" "arm64"} arch)))
            (throw (ex-info (msg/t :storage-guard-check/wrong-architecture) {:arch arch}))))
        (let [suites '[ai.miniforge.file-durability.first-publication-integration-test
                        ai.miniforge.file-durability.record-protection-integration-test
                        ai.miniforge.file-durability.launch-coordinator-test
                        ai.miniforge.file-durability.launch-handoff-test
                        ai.miniforge.file-durability.launch-queue-integration-test
                        ai.miniforge.file-durability.record-guard-integration-test
                        ai.miniforge.execution-grant.run-attempt-integration-test
                        ai.miniforge.execution-grant.run-dispatch-test
                        ai.miniforge.execution-grant.run-dispatch-integration-test
                        ai.miniforge.phase-opsv.kubernetes-native-attempt-control-integration-test]
              _ (clojure.core/run! require suites)
              result (apply clojure.test/run-tests suites)]
          (when-not (and (pos? (:test result)) (pos? (:pass result)) (clojure.test/successful? result))
            (throw (ex-info (msg/t :storage-guard-check/failed) result))))
        (finally (shutdown-agents))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run! []
  (let [workspace (fs/cwd)
        product (peer/classpath! workspace)
        tests (map #(fs/path workspace %) ["tasks" "components/file-durability/test"
                                           "components/execution-grant/test" "components/phase-opsv/test"
                                           "components/phase-opsv/test-resources" "projects/miniforge/test"])
        classpath (str/join File/pathSeparator (cons product tests))]
    (process/shell "java" "-cp" classpath "clojure.main" "-e" runner)
    (process/shell "bb" (str "-Dminiforge.test.lock-peer-classpath=" product) "-cp" classpath "-e" runner)))

(comment (run!))
