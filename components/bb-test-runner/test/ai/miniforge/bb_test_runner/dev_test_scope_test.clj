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
(ns ai.miniforge.bb-test-runner.dev-test-scope-test
  (:require [ai.miniforge.bb-test-runner.interface :as sut]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-development-tests-cover-the-tasks-and-what-they-read
  (doseq [path ["development/test/build_test.clj" "tasks/release.clj" ".github/workflows/ci.yml"
                ".github/tool-versions.json" ".miniforge/config.edn" "bb.edn" "build.clj" "compile_bricks.clj" "deps.edn" "workspace.edn"]]
    (testing (str "given a change to " path " → they are needed")
      (is (true? (sut/dev-tests-needed? [path])))))
  (testing "given one covered path among others → they are needed"
    (is (true? (sut/dev-tests-needed? ["components/x/src/core.clj" "tasks/release.clj" "docs/readme.md"])))))

(deftest ^{:stratum 0} test-other-changes-do-not-need-the-development-tests
  (testing "given no changed path → they are not needed"
    (is (false? (sut/dev-tests-needed? []))))
  (doseq [path ["components/x/src/core.clj" "bases/y/src/core.clj" "projects/z/deps.edn" "docs/readme.md" "work/a.spec.edn"
                "components/x/tasks/a.clj" "components/x/deps.edn" "bases/y/development/z.clj" "deps.edn.orig"]]
    (testing (str "given a change to " path " → they are not needed")
      (is (false? (sut/dev-tests-needed? [path]))))))
