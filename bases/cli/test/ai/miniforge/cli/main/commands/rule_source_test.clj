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
(ns ai.miniforge.cli.main.commands.rule-source-test
  "A review whose rule source lies in the repo is refused when the PR
   changes it, on a real repository (`rule-source-fixtures`): the base
   commit holds the rules, and the PR's commit changes them or not."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.pr-review.rule-source :as sut]
   [ai.miniforge.cli.main.commands.rule-source-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-changed-path-touches-the-rule-path-test
  (doseq [[changed expected] [["standards/miniforge" true] ["standards/miniforge/x.mdc" true]
                              ["standards" true] ["standards/miniforge-old/x.mdc" false]
                              ["src/a.clj" false]]]
    (is (= expected (sut/touches? "standards/miniforge" changed)) changed))
  (is (sut/touches? "" "src/a.clj") "every path touches the repo root"))

(deftest ^{:stratum 0} a-review-of-a-pr-that-changes-its-rules-is-refused-test
  (doseq [[label base-extra pr-files rules]
          [["a file under the standards directory" {} {"rules/a.mdc" fx/loosened} {:standards "rules"}]
           ["the named pack" {} {"packs/p.edn" (pr-str {:pack/rules [] :pack/id "loosened"})}
            {:pack "packs/p.edn"}]
           ["the target of a linked standards directory" {"standards" [:link "rules"]}
            {"rules/a.mdc" fx/loosened} {:standards "standards"}]
           ["a linked standards directory pointed elsewhere" {"standards" [:link "rules"]}
            {"standards" [:link "other"]} {:standards "standards"}]]]
    (testing label
      (fx/with-pr base-extra pr-files
        (fn [root base]
          (let [{:keys [output scans]} (fx/review root base rules)]
            (is (str/includes? output "come from the PR under review"))
            (is (zero? scans) "nothing is scanned")))))))

(deftest ^{:stratum 0} a-review-of-a-pr-that-leaves-its-rules-runs-test
  (testing "a PR that changes other files, or only the standards a named pack replaces"
    (doseq [[pr-files rules] [[{"src/a.clj" "(ns a2)\n"} {:standards "rules"}]
                              [{"rules/a.mdc" fx/loosened} {:pack "packs/p.edn" :standards "rules"}]]]
      (fx/with-pr {} pr-files
        (fn [root base]
          (is (= 1 (:scans (fx/review root base rules))) (pr-str rules))))))
  (testing "a change the base made after the PR branched is not the PR's"
    (fx/with-pr {} {"src/a.clj" "(ns a2)\n"}
      (fn [root _]
        (let [pr-head (fx/git! root "rev-parse" "HEAD")]
          (fx/git! root "checkout" "-q" "HEAD~1")
          (let [moved (fx/commit! root {"rules/a.mdc" fx/loosened})]
            (fx/git! root "checkout" "-q" pr-head)
            (is (= 1 (:scans (fx/review root moved {:standards "rules"})))))))))
  (testing "rules outside the repo are not checked, so no git runs"
    (is (nil? (sut/pr-rules-refusal "/no-such-repo" "origin/main" (str (fs/temp-dir) "/rules"))))))

(deftest ^{:stratum 0} a-review-that-cannot-list-the-pr-changes-is-refused-test
  (fx/with-pr {} {"src/a.clj" "(ns a2)\n"}
    (fn [root _]
      (let [{:keys [output scans]} (fx/review root "no-such-ref" {:standards "rules"})]
        (is (str/includes? output "cannot list the files the PR changes against no-such-ref"))
        (is (zero? scans))))))
