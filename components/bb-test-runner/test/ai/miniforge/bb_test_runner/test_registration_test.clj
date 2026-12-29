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
(ns ai.miniforge.bb-test-runner.test-registration-test
  "Unit tests for `test-registration`."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.bb-test-runner.fixtures :as fixtures]
            [ai.miniforge.bb-test-runner.messages :as msg]
            [ai.miniforge.bb-test-runner.test-registration :as sut]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private ^{:stratum 0} report-keys
  "The system catalog keys the two reports render."
  [:log/untested-bricks :log/untested-bricks-hint
   :log/stale-known-untested-bricks :log/stale-known-untested-bricks-hint])

(defn- ^{:stratum 0} in-workspace
  "Call F with the path of a temporary workspace holding each relative
   path in FILES, a map of path to content, and return its result. The
   workspace is deleted afterwards."
  [files f]
  (let [root (fs/create-temp-dir)]
    (try
      (doseq [[file content] files
              :let [path (fs/path root file)]]
        (fs/create-dirs (fs/parent path))
        (spit (str path) content))
      (f (str root))
      (finally
        (fs/delete-tree root)))))

(deftest ^{:stratum 0} test-untested-brick-findings-splits-unlisted-and-stale
  (testing "given an unlisted untested brick and a listed tested one → :unlisted and :stale"
    (is (= {:unlisted ["components/c"]
            :stale ["components/d"]}
           (sut/untested-brick-findings ["components/a" "components/b" "components/c"]
                                        #{"components/a" "components/d"}
                                        ["components/b" "components/d"])))))

(deftest ^{:stratum 0} test-declares-test-dir-reads-test-alias-paths
  (testing "given test among the :test alias's :extra-paths → true, else false"
    (is (true? (sut/declares-test-dir? {:aliases {:test {:extra-paths ["test"]}}})))
    (is (true? (sut/declares-test-dir? {:aliases {:test {:extra-paths ["./test"]}}})))
    (is (false? (sut/declares-test-dir? {:aliases {:test {:extra-paths ["test-resources"]}}})))
    (is (false? (sut/declares-test-dir? {:paths ["src" "test"]})))))

(deftest ^{:stratum 0} test-brick-list-report-lists-each-brick
  (testing "given two bricks → the heading, one indented line per brick, then the hint"
    (is (= ["heading" "  components/a" "  bases/b" "hint"]
           (str/split-lines
            (sut/brick-list-report "heading" ["components/a" "bases/b"] "hint"))))))

(deftest ^{:stratum 0} test-untested-bricks-report-reads-catalog
  (testing "given a brick → the catalog heading and hint around it"
    (is (= [(msg/system :log/untested-bricks)
            "  components/a"
            (msg/system :log/untested-bricks-hint)]
           (str/split-lines (sut/untested-bricks-report ["components/a"]))))))

(deftest ^{:stratum 0} test-stale-known-untested-report-names-the-list
  (testing "given the list's location → the hint names its var and file"
    (is (str/ends-with?
         (sut/stale-known-untested-report ["components/a"]
                                          {:list "known-bricks" :file "scripts/x.bb"})
         (msg/system :log/stale-known-untested-bricks-hint
                     {:list "known-bricks" :file "scripts/x.bb"})))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-system-catalog-holds-report-keys
  (testing "given the component's resources → each report key has catalog text"
    (doseq [k report-keys]
      (is (not= (name k) (msg/system k)) (str k)))))

(deftest ^{:stratum 1} test-bricks-with-tests-lists-bricks-holding-test-namespaces
  (testing "given test, helper and src files → only bricks holding a *_test file"
    (is (= ["bases/e" "components/a" "components/b"]
           (in-workspace {"components/a/test/x/a_test.clj" ""
                          "components/b/test/x/b_test.cljc" ""
                          "components/c/src/x/c.clj" ""
                          "components/d/test/x/helper.clj" ""
                          "bases/e/test/x/e_test.clj" ""}
                         sut/bricks-with-tests)))))

(deftest ^{:stratum 1} test-bricks-with-tests-without-brick-dirs
  (testing "given no bases or components dir → no bricks"
    (is (empty? (in-workspace {"src/x/core.clj" ""} sut/bricks-with-tests)))))

(deftest ^{:stratum 1} test-workspace-tested-bricks-unions-projects
  (testing "given two projects, an exclusion, an undeclared test dir and a dev project → the rest"
    (is (= #{"components/a" "components/c"}
           (in-workspace {"workspace.edn" (pr-str {:projects {"p1" {:test {:exclude ["b"]}}}})
                          "projects/p1/deps.edn" (pr-str (fixtures/project-deps "../../components/a"
                                                                                "../../components/b"))
                          "projects/p2/deps.edn" (pr-str (fixtures/project-deps "../../components/c"
                                                                                "../../components/e"))
                          "development/deps.edn" (pr-str (fixtures/project-deps "../components/d"))
                          "components/a/deps.edn" (pr-str fixtures/brick-deps)
                          "components/c/deps.edn" (pr-str fixtures/brick-deps)
                          "components/e/deps.edn" (pr-str {:paths ["src"]})}
                         sut/workspace-tested-bricks)))))

(deftest ^{:stratum 1} test-workspace-tested-bricks-rejects-config-it-cannot-read
  (let [project-deps (pr-str (fixtures/project-deps "../../components/a"))
        result (fn [files] (in-workspace files sut/workspace-tested-bricks))]
    (testing "given a workspace.edn :exclude that is not a list → an anomaly naming the file"
      (let [a (result {"workspace.edn" (pr-str {:projects {"p1" {:test {:exclude "a"}}}})
                       "projects/p1/deps.edn" project-deps})]
        (is (anomaly/anomaly? a))
        (is (str/includes? (:anomaly/message a) "workspace.edn"))))
    (testing "given a project coordinate that is not a map → an anomaly naming its deps.edn"
      (let [a (result {"workspace.edn" "{}"
                       "projects/p1/deps.edn" (pr-str {:deps {'ai.miniforge/a "../../components/a"}})})]
        (is (anomaly/anomaly? a))
        (is (str/includes? (:anomaly/message a) "projects/p1/deps.edn"))))
    (testing "given a deps.edn that is not EDN → an anomaly naming the file"
      (let [a (result {"workspace.edn" "{}" "projects/p1/deps.edn" "{:deps"})]
        (is (anomaly/anomaly? a))
        (is (str/includes? (:anomaly/message a) "projects/p1/deps.edn"))))
    (testing "given a brick's :extra-paths that is not a list → an anomaly naming its deps.edn"
      (let [a (result {"workspace.edn" "{}" "projects/p1/deps.edn" project-deps
                       "components/a/deps.edn" (pr-str {:aliases {:test {:extra-paths "test"}}})})]
        (is (anomaly/anomaly? a))
        (is (str/includes? (:anomaly/message a) "components/a/deps.edn"))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.bb-test-runner.test-registration-test)

  :leave-this-here)
