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
(ns dogfood-env-test
  "What `bb dogfood` reads before a run: EDN config, the backend a run
   would use and the command it needs, and MINIFORGE_HOME and backend
   values read the way the CLI reads them."
  (:require
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]
   [dogfood-env :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private user-config {:llm {:backend :claude}})

(def ^{:stratum 0} ^:private claude-command "claude")

(def ^{:stratum 0} ^:private claude-backend :claude)

(def ^{:stratum 0} ^:private codex-backend :codex)

(def ^{:stratum 0} ^:private opencode-backend :opencode)

(def ^{:stratum 0} ^:private chosen-home "/srv/miniforge")

(deftest ^{:stratum 0} ^:integration test-shipped-default-backend-names-a-command
  (testing "given the shipped backends.edn → its default backend names a command"
    (let [shipped-config (sut/read-edn-file sut/backends-edn-path)
          default-backend (get-in shipped-config [:backend/defaults :current])]
      (is (some? (sut/backend-command shipped-config default-backend))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private backend-config {:backend/specs {claude-backend {:command claude-command}}
                                             :backend/defaults {:current opencode-backend}})

(def ^{:stratum 1} ^:private codex-spec {:spec/llm-backend codex-backend})

(def ^{:stratum 1} ^:private string-user-config {:llm {:backend (name claude-backend)}})

(deftest ^{:stratum 1} test-blank-miniforge-home-counts-as-unset
  (testing "given a blank value → nil, as if MINIFORGE_HOME were unset"
    (is (nil? (sut/miniforge-home-override "")))
    (is (nil? (sut/miniforge-home-override "  "))))
  (testing "given no value → nil"
    (is (nil? (sut/miniforge-home-override nil))))
  (testing "given a path → that path"
    (is (= chosen-home (sut/miniforge-home-override chosen-home)))))

(deftest ^{:stratum 1} test-backend-value-reads-as-a-keyword
  (testing "given a string or a symbol → the keyword of its text"
    (is (= claude-backend (sut/backend-keyword (name claude-backend))))
    (is (= claude-backend (sut/backend-keyword (symbol (name claude-backend))))))
  (testing "given a namespaced string → a namespaced keyword, as the CLI reads it"
    (is (= :vendor/opencode (sut/backend-keyword "vendor/opencode"))))
  (testing "given a keyword → the same keyword"
    (is (= claude-backend (sut/backend-keyword claude-backend)))))

(deftest ^{:stratum 1} test-edn-file-reads-as-its-value-or-nil
  (fs/with-temp-dir [dir {:prefix "dogfood-env-"}]
    (let [config-file (str (fs/path dir "config.edn"))
          broken-file (str (fs/path dir "broken.edn"))
          missing-file (str (fs/path dir "missing.edn"))]
      (spit config-file (pr-str user-config))
      (spit broken-file "{:llm")
      (testing "given a file holding EDN → its value"
        (is (= user-config (sut/read-edn-file config-file))))
      (testing "given no file → nil"
        (is (nil? (sut/read-edn-file missing-file))))
      (testing "given a file that is not EDN → nil"
        (is (nil? (sut/read-edn-file broken-file)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-backend-names-its-command
  (testing "given a declared backend → its command"
    (is (= claude-command (sut/backend-command backend-config claude-backend))))
  (testing "given the backend as a string in user config → its command"
    (is (= claude-command
           (sut/backend-command backend-config
                                (sut/select-backend {:user-config string-user-config
                                                     :backend-config backend-config})))))
  (testing "given an undeclared backend → nil"
    (is (nil? (sut/backend-command backend-config :unknown)))))

(deftest ^{:stratum 2} test-backend-follows-the-cli-order
  (testing "given a spec that names a backend → the spec's backend, over the env var and user config"
    (is (= codex-backend
           (sut/select-backend {:spec codex-spec
                                :env-backend (name claude-backend)
                                :user-config user-config
                                :backend-config backend-config}))))
  (testing "given no spec backend → MINIFORGE_LLM_BACKEND, over user config"
    (is (= codex-backend
           (sut/select-backend {:env-backend (name codex-backend)
                                :user-config user-config
                                :backend-config backend-config}))))
  (testing "given only a user config holding the backend as a string → its keyword"
    (is (= claude-backend
           (sut/select-backend {:user-config string-user-config
                                :backend-config backend-config}))))
  (testing "given no backend set anywhere → the shipped default"
    (is (= opencode-backend (sut/select-backend {:backend-config backend-config})))))

(deftest ^{:stratum 2} test-run-backend-reads-the-spec-file
  (fs/with-temp-dir [dir {:prefix "dogfood-env-"}]
    (let [spec-file (str (fs/path dir "task.spec.edn"))]
      (spit spec-file (pr-str codex-spec))
      (testing "given an EDN spec that names a backend → that backend, whatever the environment holds"
        (is (= codex-backend (sut/run-backend backend-config spec-file)))))))
