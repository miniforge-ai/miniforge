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
(ns storage-guard-check-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [storage-guard-check :as storage]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} major
  "The storage workflow selects Java 21 even if the image defaults to 17."
  "21")

(defn- ^{:stratum 0} output-files [root]
  {"GITHUB_ENV" (str (fs/path root "env"))
   "GITHUB_PATH" (str (fs/path root "path"))})

(defn- ^{:stratum 0} jdk! [root name version]
  (let [home (fs/path root name)]
    (fs/create-dirs (fs/path home "bin"))
    (doseq [tool ["java" "javac"]]
      (fs/set-posix-file-permissions (fs/create-file (fs/path home "bin" tool)) "rwx------"))
    (spit (str (fs/path home "release")) (str "JAVA_VERSION=\"" version "\"\n"))
    (str home)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-select-the-native-jdk-in-either-image-layout
  (fs/with-temp-dir [root {}]
    (let [native (jdk! root "native" "21.0.13")
          legacy (jdk! root "legacy" major)]
      (doseq [[vars selected] [[{"JAVA_HOME_21_X64" legacy} legacy]
                               [{"JAVA_HOME_21_ARM64" native "JAVA_HOME_21_X64" legacy} native]]]
        (fs/with-temp-dir [out {}]
          (let [{env "GITHUB_ENV" path "GITHUB_PATH" :as files} (output-files out)]
            (spit env "KEEP=1\n")
            (storage/select-jdk! major (merge files vars))
            (is (= (str "KEEP=1\nJAVA_HOME=" selected "\n") (slurp env)))
            (is (= (str (fs/path selected "bin") "\n") (slurp path)))))))))

(deftest ^{:stratum 1 :integration true} test-dont-publish-a-broken-jdk
  (fs/with-temp-dir [root {}]
    (let [files (output-files root)
          wrong (jdk! root "wrong" "17.0.1")
          partial (jdk! root "partial" major)
          invalid (jdk! root "invalid" "unknown")
          multiline (jdk! root "bad\nINJECT=true" major)]
      (fs/delete (fs/path partial "bin" "javac"))
      (is (thrown? clojure.lang.ExceptionInfo (storage/select-jdk! nil files)))
      (doseq [home [nil wrong partial invalid (str root) multiline]]
        (is (thrown? clojure.lang.ExceptionInfo
                     (storage/select-jdk! major (assoc files "JAVA_HOME_21_X64" home))))
        (is (not-any? fs/exists? (vals files)))))))

(deftest ^{:stratum 1 :integration true} test-require-both-executables-before-writing-either-command-file
  (doseq [tool ["java" "javac"]]
    (fs/with-temp-dir [root {}]
      (let [jdk (jdk! root "complete" major)
            files (output-files root)
            binary (fs/path jdk "bin" tool)]
        (fs/set-posix-file-permissions binary "rw-------")
        (is (not (fs/executable? binary)))
        (is (thrown? clojure.lang.ExceptionInfo
                     (storage/select-jdk! major (assoc files "JAVA_HOME_21_X64" jdk))))
        (is (not-any? fs/exists? (vals files)))))))
