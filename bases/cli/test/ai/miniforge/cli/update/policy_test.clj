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
(ns ai.miniforge.cli.update.policy-test
  "The update check's pure rules: DateVer order, install method, asset
   name, when a check is due and when a notice may print."
  (:require
   [ai.miniforge.cli.update.policy :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} parse-version-test
  (testing "DateVer with or without a leading v"
    (is (= [2026 12 16 1] (sut/parse-version "2026.12.16.1")))
    (is (= [2026 12 16 12] (sut/parse-version "v2026.12.16.12"))))
  (testing "anything else is nil"
    (is (nil? (sut/parse-version "dev")))
    (is (nil? (sut/parse-version nil)))
    (is (nil? (sut/parse-version "2026.12.16")))
    (is (nil? (sut/parse-version "main")))
    (is (nil? (sut/parse-version "2026.12.17.9223372036854775808")))))

(deftest ^{:stratum 0} release-version-test
  (testing "a published DateVer release yields its version without the v"
    (is (= "2026.12.16.1" (sut/release-version {:tag_name "v2026.12.16.1"}))))
  (testing "drafts, prereleases and odd tags yield nil"
    (is (nil? (sut/release-version {:tag_name "v2026.12.16.1" :draft true})))
    (is (nil? (sut/release-version {:tag_name "v2026.12.16.1" :prerelease true})))
    (is (nil? (sut/release-version {:tag_name "main"})))
    (is (nil? (sut/release-version {})))))

(deftest ^{:stratum 0} jar-path-test
  (testing "a resource inside a jar yields the jar's path"
    (is (= "/home/a/.local/lib/miniforge/miniforge.jar"
           (sut/jar-path
            "jar:file:/home/a/.local/lib/miniforge/miniforge.jar!/miniforge/version.edn"))))
  (testing "an escaped path is decoded"
    (is (= "/Users/a b/miniforge.jar"
           (sut/jar-path "jar:file:/Users/a%20b/miniforge.jar!/miniforge/version.edn"))))
  (testing "a path with an unescaped space, as Babashka gives it, is read"
    (is (= "/Users/a b/miniforge.jar"
           (sut/jar-path "jar:file:/Users/a b/miniforge.jar!/miniforge/version.edn"))))
  (testing "unescaped ? and # stay part of the path"
    (is (= "/tmp/a?b/miniforge.jar"
           (sut/jar-path "jar:file:/tmp/a?b/miniforge.jar!/miniforge/version.edn")))
    (is (= "/tmp/a#b/miniforge.jar"
           (sut/jar-path "jar:file:/tmp/a#b/miniforge.jar!/miniforge/version.edn"))))
  (testing "a resource on disk or no resource yields nil"
    (is (nil? (sut/jar-path "file:/src/miniforge/version.edn")))
    (is (nil? (sut/jar-path nil)))))

(deftest ^{:stratum 0} newer?-test
  (testing "later dates and later same-day releases are newer"
    (is (sut/newer? "2026.12.16.1" "2026.12.16.2"))
    (is (sut/newer? "2026.12.16.9" "2026.12.16.10"))
    (is (sut/newer? "2026.12.16.3" "2026.12.17.1")))
  (testing "the same or an older version is not newer"
    (is (not (sut/newer? "2026.12.16.1" "2026.12.16.1")))
    (is (not (sut/newer? "2026.12.17.1" "2026.12.16.4"))))
  (testing "a dev build or an unreadable latest never prompts"
    (is (not (sut/newer? "dev" "2026.12.16.1")))
    (is (not (sut/newer? "2026.12.16.1" nil)))))

(deftest ^{:stratum 0} install-method-test
  (testing "Homebrew's Cellar, on macOS and Linux"
    (is (= :homebrew (sut/install-method
                      "/opt/homebrew/Cellar/miniforge/2026.12.16.1/libexec/miniforge.jar")))
    (is (= :homebrew (sut/install-method
                      "/home/linuxbrew/.linuxbrew/Cellar/miniforge/2026.12.16.1/libexec/miniforge.jar"))))
  (testing "Scoop's apps folder, with Windows separators"
    (is (= :scoop (sut/install-method
                   "C:\\Users\\a\\scoop\\apps\\miniforge\\2026.12.16.1\\miniforge.jar"))))
  (testing "any other jar is a direct install; no jar is a source checkout"
    (is (= :direct (sut/install-method "/home/a/.local/lib/miniforge/miniforge.jar")))
    (is (= :source (sut/install-method nil)))))

(deftest ^{:stratum 0} asset-name-test
  (is (= "miniforge-macos-arm64" (sut/asset-name "Mac OS X")))
  (is (= "miniforge-linux-x86_64" (sut/asset-name "Linux")))
  (is (nil? (sut/asset-name "Windows 11"))))

(deftest ^{:stratum 0} check-due?-test
  (is (sut/check-due? nil 1000))
  (is (not (sut/check-due? 1000 (+ 1000 sut/check-interval-ms -1))))
  (is (sut/check-due? 1000 (+ 1000 sut/check-interval-ms))))

(deftest ^{:stratum 0} notice-allowed?-test
  (testing "a terminal with nothing set allows a notice"
    (is (sut/notice-allowed? {:env {} :tty? true})))
  (testing "no terminal, the opt-out or CI keeps it quiet"
    (is (not (sut/notice-allowed? {:env {} :tty? false})))
    (is (not (sut/notice-allowed? {:env {sut/opt-out-env "1"} :tty? true})))
    (is (not (sut/notice-allowed? {:env {sut/ci-env "true"} :tty? true}))))
  (testing "a blank value does not count as set"
    (is (sut/notice-allowed? {:env {sut/opt-out-env " "} :tty? true}))))

(deftest ^{:stratum 0} upgrade-plan-test
  (is (= {:action :run-command :command ["brew" "upgrade" "miniforge"]}
         (sut/upgrade-plan :homebrew)))
  (is (= {:action :run-command :command ["scoop" "update" "miniforge"]}
         (sut/upgrade-plan :scoop)))
  (is (= {:action :replace-jar} (sut/upgrade-plan :direct)))
  (is (= {:action :none} (sut/upgrade-plan :source))))

(deftest ^{:stratum 0} notice-version-test
  (let [ctx {:current "2026.12.16.1" :latest "2026.12.17.1" :env {} :tty? true}]
    (testing "a newer release in a terminal is named"
      (is (= "2026.12.17.1" (sut/notice-version ctx))))
    (testing "nothing when up to date, quiet, or a dev build"
      (is (nil? (sut/notice-version (assoc ctx :latest "2026.12.16.1"))))
      (is (nil? (sut/notice-version (assoc ctx :tty? false))))
      (is (nil? (sut/notice-version (assoc ctx :current "dev")))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.update.policy-test))
