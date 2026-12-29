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
(ns ai.miniforge.compliance-scanner.scan-diff-integration-test
  "The diff that the scanner reads, from a real git repository."
  (:require
   [ai.miniforge.compliance-scanner.scan-diff-plan :as sut]
   [ai.miniforge.git-repo-fixtures :refer [commit-text! git! repo!]]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-diff-is-git-s-own
  (let [root (str (fs/create-temp-dir {:prefix "scan-diff"}))]
    (try
      (let [repo (repo! (fs/path root "repo") {"a.txt" "old\n" ".gitattributes" "a.txt diff=mine\n"})]
        (commit-text! repo "new\n")
        (doseq [[k program] [["diff.external" "echo external"]
                             ["diff.mine.command" "echo command"]
                             ["diff.mine.textconv" "echo converted"]]]
          (testing (str "given a program in " k " → the lines of the file as git has them")
            (git! repo "config" k program)
            (is (str/includes? (str (sut/git-diff repo "HEAD~1")) "\n-old\n+new\n"))
            (git! repo "config" "--unset" k)))
        (testing "given diffs that go into submodules, and one whose own config names a diff program → it does not run"
          (let [module (repo! (fs/path repo "module") {"m.txt" "old\n"})]
            (git! repo "add" "module")
            (git! repo "commit" "-q" "-m" "module")
            (spit (str (fs/path module "m.txt")) "new\n")
            (git! module "commit" "-q" "-am" "new")
            (git! repo "commit" "-q" "-am" "newer module")
            (git! module "config" "diff.external" "echo external")
            (git! repo "config" "diff.submodule" "diff")
            (let [diff (str (sut/git-diff repo "HEAD~1"))]
              (is (str/includes? diff "+Subproject commit "))
              (is (not (str/includes? diff "external")))))))
      (finally (fs/delete-tree root)))))
