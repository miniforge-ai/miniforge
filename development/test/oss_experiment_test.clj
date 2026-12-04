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
(ns oss-experiment-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [oss-experiment :as experiment]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} write! [root path text]
  (let [file (fs/path root path)]
    (fs/create-dirs (fs/parent file))
    (spit (str file) text)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} candidate-test-inputs-are-identical-while-production-stays-at-each-revision
  (let [root (str (fs/create-temp-dir {:prefix "catalog-input-fixture-"}))
        git (partial experiment/execute! root "git")
        source "components/example/src/example/core.clj"
        test "components/example/test/example/core_test.cljc"
        resource "components/fixtures/test-resources/expected.edn"
        obsolete "components/obsolete/test/old.clj"]
    (try
      (git "init" "-b" "main")
      (doseq [[key value] {"user.name" "Fixture" "user.email" "fixture@miniforge.ai" "commit.gpgsign" "false"}]
        (git "config" key value))
      (doseq [path [source test resource obsolete]] (write! root path "baseline"))
      (git "add" ".")
      (git "commit" "-m" "Baseline")
      (let [baseline (git "rev-parse" "HEAD")]
        (doseq [path [source test resource]] (write! root path "candidate"))
        (fs/delete (fs/path root obsolete))
        (git "add" ".")
        (git "commit" "-m" "Candidate")
        (let [head (git "rev-parse" "HEAD")
              candidate (experiment/frozen-tests! root baseline head)]
          (git "reset" "--hard" baseline)
          (let [before (experiment/frozen-tests! root baseline head)]
            (is (= candidate before))
            (is (= baseline (git "rev-parse" "HEAD")))
            (is (= "baseline" (slurp (str (fs/path root source)))))
            (doseq [path [test resource]] (is (= "candidate" (slurp (str (fs/path root path))))))
            (is (not (fs/exists? (fs/path root obsolete))))
            (is (= [test] (:tests before)))
            (is (= (experiment/digest (pr-str before)) (experiment/digest (pr-str candidate)))))))
      (finally (fs/delete-tree root)))))
