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
(ns integration-shards-test
  (:require [clj-yaml.core :as yaml]
            [clojure.test :refer [deftest is testing]]
            [integration-shards :as shards]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} inventory [projects]
  (for [[project tests] projects
        test-ns tests]
    [project test-ns]))

(defn- ^{:stratum 0} workflow-jobs []
  (:jobs (yaml/parse-string (slurp ".github/workflows/ci.yml"))))

(deftest ^{:stratum 0} shard-routing-test
  (let [opsv "ai.miniforge.phase-opsv.trial-test"
        grant "ai.miniforge.execution-grant.authorization-test"
        new-family "ai.miniforge.phase-opsv-next.trial-test"
        projects {"cli" [opsv grant new-family] "another" [grant]}]
    (testing "Only whole namespace families move; the project is part of test identity"
      (is (= {"cli" [opsv]} (shards/select-tests projects "opsv")))
      (is (= {"cli" [grant] "another" [grant]} (shards/select-tests projects "authority")))
      (is (= {"cli" [new-family]} (shards/select-tests projects "remaining"))))
    (testing "Unknown or empty shards and broken discovery never pass silently"
      (is (thrown? Exception (shards/select-tests projects "typo")))
      (is (thrown? Exception (shards/select-tests {"cli" [grant]} "opsv")))
      (is (thrown? Exception (shards/select-tests (assoc projects "broken" []) "opsv"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} ci-coverage-test
  (let [jobs (workflow-jobs)
        suites (get-in jobs [:suites :strategy :matrix :suite])
        projects (shards/plan nil)
        groups (map shards/plan (remove #{"polylith"} suites))]
    (testing "CI runs Polylith once and every discovered project/namespace pair exactly once"
      (is (= 1 (get (frequencies suites) "polylith")))
      (is (= (zipmap (inventory projects) (repeat 1))
             (frequencies (mapcat inventory groups)))))
    (testing "Test keeps its name and requires the matrix before Build and stable tagging"
      (is (false? (get-in jobs [:suites :strategy :fail-fast])))
      (is (= "Test" (get-in jobs [:test :name])))
      (is (= ["suites"] (get-in jobs [:test :needs])))
      (is (= "always()" (get-in jobs [:test :if])))
      (doseq [job [:build :stable-tag :main-status]]
        (is (some #{"test"} (get-in jobs [job :needs])))))))
