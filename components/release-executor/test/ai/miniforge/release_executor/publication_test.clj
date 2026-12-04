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
(ns ai.miniforge.release-executor.publication-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [ai.miniforge.release-executor.core-sandbox-test :as sandbox-fixtures]
            [ai.miniforge.release-executor.publication :as sut]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} missing-committed-document-refuses-publication
  (is (false? (:success? (sut/publish-committed-release {:code-artifacts []} {})))))

(deftest ^{:stratum 0} publishing-a-documented-commit-neither-amends-nor-bypasses-hooks
  (let [responses {"rev-parse --abbrev-ref" {:exit-code 0 :stdout "feature/test-change" :stderr ""}
                   "git rev-parse HEAD" {:exit-code 0 :stdout "abc123" :stderr ""}
                   "gh pr create" {:exit-code 0 :stdout "https://github.com/o/r/pull/7" :stderr ""}}
        [executor commands] (sandbox-fixtures/create-mock-executor :responses responses)
        prepared {:branch "feature/test-change" :base-branch "main" :commit-sha "abc123"
                  :code-artifacts [{:code/files [{:path "docs/pull-requests/change.md"}]}]
                  :release-meta {:release/pr-title "A reviewed change" :release/pr-body "A reviewed change"}}
        result (sut/publish-committed-release prepared {:executor executor :environment-id "mock-env" :worktree-path "/tmp/wt" :create-pr? true})]
    (is (:success? result))
    (is (= "abc123" (get-in result [:artifacts 0 :artifact/content :commit-sha])))
    (is (some #(str/includes? % "git push") @commands))
    (is (not-any? #(or (str/includes? % "git commit") (str/includes? % "--no-verify")) @commands))))
