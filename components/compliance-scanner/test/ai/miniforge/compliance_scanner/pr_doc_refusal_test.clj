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
(ns ai.miniforge.compliance-scanner.pr-doc-refusal-test
  "A rule's PR doc is written in the repo under a one-segment name, and a
   rule whose PR doc is not written opens no PR. Git and gh are recorded
   rather than run; the links point into the fixture
   (`repo-write-fixtures`)."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [ai.miniforge.compliance-scanner.execute-git :as git]
            [ai.miniforge.compliance-scanner.execute-pr-doc :as pr-doc]
            [ai.miniforge.compliance-scanner.interface :as scanner]
            [ai.miniforge.compliance-scanner.repo-write-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private doc-path
  "The PR doc path of the fixture rule on the date `run-execute` fixes."
  "docs/pull-requests/2026-01-01-fix-210-nil-safe-map-access.md")

(defn- ^{:stratum 0} task
  "A plan task fixing the violation in regular.clj, for a rule with
   `category` and `title`."
  [category title]
  {:task/id (random-uuid) :task/deps #{} :task/file "regular.clj" :task/rule-id :std/clojure
   :task/violations [{:rule/id :std/clojure :rule/category category :rule/title title
                      :file "regular.clj" :line 2 :current "(or (:timeout m) 5000)"
                      :suggested "(get m :timeout 5000)" :auto-fixable? true}]})

(deftest ^{:stratum 0} pr-doc-filename-is-one-segment-test
  (with-redefs [pr-doc/today-str (constantly "2026-01-01")]
    (doseq [[category title] [["../../outside" "Nil-safe map access"]
                              ["210" "../../x/y"]
                              ["a/b\\c" ".hidden/../title"]
                              [".." ".."]]]
      (testing (pr-str [category title])
        (let [path (pr-doc/pr-doc-filename category title)
              file (subs path (count "docs/pull-requests/"))]
          (is (str/starts-with? path "docs/pull-requests/2026-01-01-fix-"))
          (is (str/ends-with? file ".md"))
          (is (not-any? #(str/includes? file %) ["/" "\\" ".."]))
          (is (not (str/starts-with? file "."))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-execute
  "Run `execute!` fixing regular.clj for a rule with `category` and
   `title`, with the date fixed and git and gh recorded rather than run.
   Returns `{:result <execute! result> :calls [[<arg> ...] ...]}`."
  [repo category title]
  (let [calls (atom [])]
    (with-redefs [pr-doc/today-str          (constantly "2026-01-01")
                  git/reset-to-origin-main! (fn [& _] nil)
                  git/create-rule-branch!   (fn [& _] nil)
                  git/git!                  (fn [_ & args] (swap! calls conj (vec args)) "")
                  shell/sh                  (fn [& args] (swap! calls conj (vec args))
                                              {:exit 0 :out "https://example.invalid/pull/1\n"})]
      {:result (scanner/execute! {:dag-tasks [(task category title)]} repo)
       :calls  @calls})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-linked-pr-doc-path-opens-no-pr-test
  (doseq [[label rel kind] [["docs/pull-requests is a link" "docs/pull-requests" :dir]
                            ["docs, a directory further up, is a link" "docs" :dir]
                            ["the PR doc itself is a link" doc-path :file]]]
    (testing label
      (fx/with-fixture
        (fn [{:keys [repo outside]}]
          (fx/link! repo rel (fx/link-target outside kind))
          (let [before                 (fx/tree outside)
                {:keys [result calls]} (run-execute repo "210" "Nil-safe map access")]
            (is (= before (fx/tree outside)) "nothing is made or written outside the repo")
            (is (= [] (:prs result)))
            (is (= [0 0] [(:violations-fixed result) (:files-changed result)]))
            (is (= [[doc-path :symlink]]
                   (mapv (comp (juxt :file :reason) :anomaly/data) (:files-refused result))))
            (is (= [["checkout" "--" "regular.clj"]] calls)
                "the patched file is checked out again; no add, commit, push or gh call")))))))

(deftest ^{:stratum 2} a-rule-whose-category-and-title-climb-writes-its-doc-in-the-repo-test
  (fx/with-fixture
    (fn [{:keys [repo outside]}]
      (let [before   (fx/tree outside)
            expected "docs/pull-requests/2026-01-01-fix-outside-z-x-y.md"
            {:keys [result]} (run-execute repo "/../../../../outside/z" "../x/y")]
        (is (= before (fx/tree outside)) "nothing is written outside the repo")
        (is (= [expected] (mapv :pr-doc (:prs result))))
        (is (.isFile (io/file repo expected)))))))
