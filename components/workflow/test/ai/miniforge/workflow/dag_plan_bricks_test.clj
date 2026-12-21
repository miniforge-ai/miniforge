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
(ns ai.miniforge.workflow.dag-plan-bricks-test
  "Tests for `dag-plan-bricks`."
  (:require
   [ai.miniforge.workflow.dag-plan-bricks :as sut]
   [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-brick-name-pattern-matches-whole-names
  (let [pattern (sut/brick-name-pattern "index-quality")]
    (testing "given the name in namespace, call and path forms → matches"
      (doseq [s ["index-quality.interface" "index-quality/measure-quality"
                 "src/ai/miniforge/index_quality/core.clj" "deps on index-quality, logging"]]
        (is (re-find pattern s) s)))
    (testing "given the name inside a longer name → no match"
      (doseq [s ["repo-index-quality-measured" "index-quality-v2" "repo_index_quality"]]
        (is (nil? (re-find pattern s)) s)))))

(deftest ^{:stratum 0} test-brick-deps-dir-reads-brick-roots
  (testing "given a brick's deps.edn → its directory; other paths → nil"
    (is (= "components/canary" (sut/brick-deps-dir "components/canary/deps.edn")))
    (is (= "bases/cli" (sut/brick-deps-dir "bases/cli/deps.edn")))
    (doseq [path ["components/canary/test/deps.edn" "projects/p/deps.edn"
                  "components/deps.edn" "deps.edn" "components/canary/src/x.clj"]]
      (is (nil? (sut/brick-deps-dir path)) path))))

(deftest ^{:stratum 0} test-created-bricks-skips-existing-bricks
  (testing "given deps.edn files of a new and an existing brick → only the new brick"
    (is (= ["components/canary"]
           (sut/created-bricks {:task/exclusive-files ["components/canary/deps.edn"
                                                       "components/event-stream/deps.edn"
                                                       "components/canary/src/x.clj"]}
                               #{"components/event-stream"})))))

(deftest ^{:stratum 0} test-names-brick-reads-description-and-files
  (testing "given the brick in the description or a file path → true"
    (is (true? (sut/names-brick? {:task/description "Uses canary.interface/run."}
                                 "components/canary")))
    (is (true? (sut/names-brick? {:task/exclusive-files ["components/canary/test/x_test.clj"]}
                                 "components/canary"))))
  (testing "given only a longer name or no text → false"
    (is (false? (sut/names-brick? {:task/description "Emits canary-failed events."}
                                  "components/canary")))
    (is (false? (sut/names-brick? {} "components/canary")))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-plan-bricks-test)

  :leave-this-here)
