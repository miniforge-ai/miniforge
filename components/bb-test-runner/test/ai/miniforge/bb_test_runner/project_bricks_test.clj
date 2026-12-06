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
(ns ai.miniforge.bb-test-runner.project-bricks-test
  "Unit tests for `project-bricks`."
  (:require [ai.miniforge.bb-test-runner.fixtures :as fixtures]
            [ai.miniforge.bb-test-runner.project-bricks :as sut]
            [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-local-root-names-a-brick-dir
  (testing "given brick and non-brick :local/root paths → brick dirs, else nil"
    (is (= "components/anomaly" (sut/local-root->brick-dir "../../components/anomaly")))
    (is (= "bases/cli" (sut/local-root->brick-dir "../../bases/cli")))
    (is (nil? (sut/local-root->brick-dir "../../projects/other")))
    (is (nil? (sut/local-root->brick-dir "vendor"))))
  (testing "given a path Polylith does not read as a brick → nil"
    (is (nil? (sut/local-root->brick-dir "../components/anomaly")))
    (is (nil? (sut/local-root->brick-dir "../../../other/components/anomaly"))))
  (testing "given a trailing /. → Polylith's verbatim name, which no brick dir has"
    (is (= "components/anomaly/." (sut/local-root->brick-dir "../../components/anomaly/.")))))

(deftest ^{:stratum 0} test-project-tested-bricks-applies-test-settings
  (let [deps (fixtures/project-deps "../../components/a" "../../bases/b")]
    (testing "given no :test settings → every :local/root brick"
      (is (= #{"components/a" "bases/b"} (sut/project-tested-bricks deps nil))))
    (testing "given an :exclude → the excluded brick is left out"
      (is (= #{"bases/b"} (sut/project-tested-bricks deps {:exclude ["a"]}))))
    (testing "given an :include → only the included brick"
      (is (= #{"components/a"} (sut/project-tested-bricks deps {:include ["a"]}))))
    (testing "given a test-only brick in the :test alias → it is tested too"
      (is (= #{"components/a" "bases/b" "components/t"}
             (sut/project-tested-bricks
              (assoc-in deps [:aliases :test :extra-deps]
                        {'ai.miniforge/t {:local/root "../../components/t"}})
              nil))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.bb-test-runner.project-bricks-test)

  :leave-this-here)
