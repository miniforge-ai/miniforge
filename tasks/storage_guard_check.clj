;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns storage-guard-check
  "Run real publication races without treating runner storage as a qualified deployment."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [storage-peer-runtime :as peer]
            [task-messages :as msg])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} installed? [home major]
  (and (string? home) (fs/absolute? home) (not (re-find #"[\r\n:]" home))
       (every? (fn [tool]
                 (let [file (fs/path home "bin" tool)]
                   (and (fs/regular-file? file) (fs/executable? file))))
               ["java" "javac"])
       (let [release (fs/path home "release")]
         (and (fs/regular-file? release)
              (= major (second (re-find #"(?m)^JAVA_VERSION=\"([0-9]+)[.\"]" (slurp (str release)))))))))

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

(defn ^{:stratum 1} select-jdk!
  "Select the installed JDK before running either peer. The JVM still checks its native architecture."
  [major env]
  ;; Ubuntu ARM64 currently publishes the native installation under the X64 name.
  (let [prefix (str "JAVA_HOME_" major "_")
        home (or (get env (str prefix "ARM64")) (get env (str prefix "X64")))]
    (when-not (and (string? major) (re-matches #"[0-9]+" major) (installed? home major))
      (throw (ex-info (msg/t :storage-guard-check/missing-jdk {:major major}) {:major major})))
    (spit (get env "GITHUB_ENV") (str "JAVA_HOME=" home "\n") :append true)
    (spit (get env "GITHUB_PATH") (str (fs/path home "bin") "\n") :append true)))

(defn ^{:stratum 1} run! []
  (let [workspace (fs/cwd)
        product (peer/classpath! workspace)
        tests (map #(fs/path workspace %) ["tasks" "components/file-durability/test"
                                           "components/effect-transaction/test"
                                           "components/execution-grant/test" "components/phase-opsv/test"
                                           "components/phase-opsv/test-resources" "projects/miniforge/test"])
        classpath (str/join File/pathSeparator (cons product tests))]
    (process/shell "java" "-cp" classpath "clojure.main" "-e" runner)
    (process/shell "bb" (str "-Dminiforge.test.lock-peer-classpath=" product) "-cp" classpath "-e" runner)))

(comment (run!))
