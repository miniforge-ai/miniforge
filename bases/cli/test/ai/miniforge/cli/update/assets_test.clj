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
(ns ai.miniforge.cli.update.assets-test
  "Finding a release's direct-install asset and its published checksum."
  (:require
   [ai.miniforge.cli.update.assets :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} release
  {:tag_name "v2026.12.16.2"
   :assets [{:name "miniforge-linux-x86_64"
             :browser_download_url "https://example.test/miniforge-linux-x86_64"}
            {:name "miniforge-linux-x86_64.sha256"
             :browser_download_url "https://example.test/miniforge-linux-x86_64.sha256"}
            {:name "miniforge-macos-arm64"
             :browser_download_url "https://example.test/miniforge-macos-arm64"}]})

(def ^{:stratum 0} digest
  "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

(deftest ^{:stratum 0} paths-beside-the-jar-test
  (is (= "/a/miniforge.jar.previous" (sut/previous-jar "/a/miniforge.jar")))
  (is (= "/a/miniforge.jar.download" (sut/staged-jar "/a/miniforge.jar"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} published-sha256-test
  (testing "the digest that opens shasum output, lower-cased"
    (is (= digest (sut/published-sha256 (str digest "  miniforge-linux-x86_64\n"))))
    (is (= digest (sut/published-sha256 (str (str/upper-case digest) "\n")))))
  (testing "no digest yields nil"
    (is (nil? (sut/published-sha256 "")))
    (is (nil? (sut/published-sha256 nil)))
    (is (nil? (sut/published-sha256 (str digest "ff  file"))))))

(deftest ^{:stratum 1} download-plan-test
  (testing "an asset with its checksum yields both URLs"
    (is (= {:jar-url "https://example.test/miniforge-linux-x86_64"
            :sha256-url "https://example.test/miniforge-linux-x86_64.sha256"}
           (sut/download-plan release "miniforge-linux-x86_64"))))
  (testing "a missing checksum or asset yields nil"
    (is (nil? (sut/download-plan release "miniforge-macos-arm64")))
    (is (nil? (sut/download-plan release "miniforge-windows-x86_64.zip")))
    (is (nil? (sut/download-plan nil "miniforge-linux-x86_64")))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.update.assets-test))
