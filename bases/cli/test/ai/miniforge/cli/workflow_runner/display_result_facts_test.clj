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
(ns ai.miniforge.cli.workflow-runner.display-result-facts-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.workflow-runner.display-result-facts :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} failed-dag
  "A DAG result as `finalize-dag` builds it when one task failed after two
   others opened pull requests."
  {:success? false
   :tasks-completed 2
   :tasks-failed 1
   :pr-infos [{:pr-url "https://github.com/org/repo/pull/1"}
              {:pr/url "https://github.com/org/repo/pull/2"}]})

(def ^{:stratum 0} failed-dag-urls
  ["https://github.com/org/repo/pull/1" "https://github.com/org/repo/pull/2"])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-failed-or-cancelled-dag-run-lists-its-finished-tasks-pull-requests
  (doseq [status [:failed :cancelled]]
    (testing (str "given a " (name status) " run whose DAG failed after two tasks opened PRs → both URLs")
      (is (= failed-dag-urls
             (sut/extract-pr-urls {:execution/status status
                                   :execution/dag-result failed-dag}))))))

(deftest ^{:stratum 1} test-a-completed-run-lists-no-pull-request-from-a-restored-failed-dag
  (testing "given a resumed run that completed with the earlier attempt's failed DAG result → none of its PRs"
    (is (nil? (sut/extract-pr-urls {:execution/status :completed
                                    :execution/dag-result failed-dag})))))

(deftest ^{:stratum 1} test-a-failed-run-after-a-successful-dag-lists-each-pull-request-once
  (testing "given a failed run whose DAG succeeded, with its PRs in both places → each URL once"
    (is (= failed-dag-urls
           (sut/extract-pr-urls {:execution/status :failed
                                 :execution/dag-result (assoc failed-dag :success? true :tasks-failed 0)
                                 :execution/dag-pr-infos (:pr-infos failed-dag)})))))
