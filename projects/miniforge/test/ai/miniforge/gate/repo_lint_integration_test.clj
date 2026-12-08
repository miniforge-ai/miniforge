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
(ns ai.miniforge.gate.repo-lint-integration-test
  "The :repo-lint gate with a declared linter that outlives its deadline.
   The call waits that deadline out, so this runs with the project's
   integration tests; the gate component's repo-lint-test covers the rest."
  (:require [ai.miniforge.gate.repo-lint-test :as repo-lint]
            [ai.miniforge.gate.stale-references-test :as git-fixture]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} short-timeout-ms
  "A deadline the outliving command below cannot meet."
  300)

(def ^{:stratum 0} outliving-command
  "A linter that outlives `short-timeout-ms` by far. The changed paths the
   gate appends land in the shell's positional parameters, unused."
  ["sh" "-c" "sleep 600"])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-linter-past-its-deadline-denies
  (testing "given a command past its :timeout-ms → denied with the deadline"
    (let [dir    (git-fixture/temp-git-repo
                  {".miniforge/config.edn" (repo-lint/declaration-edn outliving-command :timeout-ms short-timeout-ms)})
          base   (git-fixture/head-sha dir)
          _      (repo-lint/write! dir {"src/wide.clj" repo-lint/wide-src})
          result (repo-lint/check dir base)]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) (str short-timeout-ms " ms"))))))
