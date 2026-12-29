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
(ns ai.miniforge.cli.main.commands.pr-review-url-test
  "`pr review <url>` on a real repository (`rule-source-fixtures`): the
   PR's head is fetched from a bare origin into a temporary worktree and
   reviewed there, and the rules are read from the operator's checkout,
   which is not switched. gh and the scan are stubbed; git runs. The
   fixture repo's own config gets the origin remote."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.pr :as pr]
   [ai.miniforge.cli.main.commands.rule-source-fixtures :as fx]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.compliance-scanner.interface :as scanner]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} review-url!
  "Run `pr review` on PR 7 from `root`, with base `base` and head `head`
   from gh and the standards at `root`/rules. Returns `{:exits :scans
   :output}`; each scan records the HEAD of the repo it ran in, the rule
   it was given and that repo's own copy of the rule."
  [root base head]
  (let [exits  (atom [])
        scans  (atom [])
        scan   (fn [repo standards & _]
                 (swap! scans conj {:head    (fx/git! repo "rev-parse" "HEAD")
                                    :rule    (slurp (str standards "/a.mdc"))
                                    :pr-rule (slurp (str repo "/rules/a.mdc"))})
                 fx/passed)
        output (with-out-str
                 (binding [*err* *out*]
                   (with-redefs-fn {#'shared/exit!      #(swap! exits conj %)
                                    #'pr/working-dir    (constantly root)
                                    #'pr/gh-pr-base-ref (constantly base)
                                    #'pr/gh-pr-head-sha (constantly head)
                                    #'scanner/pr-review scan}
                     #(pr/pr-review-cmd {:url "https://github.com/o/r/pull/7" :standards (str root "/rules")}))))]
    {:exits @exits :scans @scans :output output}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-url-flow-reviews-the-pr-in-a-worktree-with-the-operators-rules-test
  (fx/with-pr {} {"rules/a.mdc" fx/loosened}
    (fn [root base]
      (let [head   (fx/git! root "rev-parse" "HEAD")
            origin (str (fs/create-temp-dir {:prefix "pr-review-origin-"}))]
        (try
          (fx/git! origin "init" "-q" "--bare")
          (fx/git! root "push" "-q" origin "HEAD:refs/pull/7/head")
          (fx/git! root "remote" "add" "origin" origin)
          (testing "from a checkout on the base, the PR's head is reviewed against the base's rules"
            (fx/git! root "checkout" "-q" "--detach" base)
            (let [{:keys [exits scans]} (review-url! root base head)]
              (is (= [] exits))
              (is (= [{:head head :rule fx/rule-mdc :pr-rule fx/loosened}] scans))
              (is (= base (fx/git! root "rev-parse" "HEAD")) "the operator's checkout is not switched")
              (is (= 1 (count (str/split-lines (fx/git! root "worktree" "list")))) "the worktree is removed")))
          (testing "from a checkout on the PR's head, whose rules the PR changed, the review is refused"
            (fx/git! root "checkout" "-q" "--detach" head)
            (let [{:keys [exits scans output]} (review-url! root base head)]
              (is (= [1] exits))
              (is (= [] scans))
              (is (str/includes? output "rules/a.mdc"))))
          (finally (fs/delete-tree origin)))))))
