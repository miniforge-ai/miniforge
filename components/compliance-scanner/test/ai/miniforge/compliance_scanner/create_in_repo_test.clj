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
(ns ai.miniforge.compliance-scanner.create-in-repo-test
  "`symlink/create-in-repo!` writes a file under a repo root through no
   symbolic link and to no path outside the root. The links point into
   the fixture (`repo-write-fixtures`)."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [ai.miniforge.compliance-scanner.repo-write-fixtures :as fx]
            [ai.miniforge.compliance-scanner.symlink :as symlink]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private doc
  "The path the tests write."
  "docs/pull-requests/x.md")

(defn- ^{:stratum 0} refused-as
  "`[<type> <file> <reason>]` of anomaly `result`."
  [result]
  [(:anomaly/type result) (:file (:anomaly/data result)) (:reason (:anomaly/data result))])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-plain-path-is-written-with-its-directories-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (is (nil? (symlink/create-in-repo! repo doc "doc")))
      (is (= "doc" (slurp (io/file repo doc)))))))

(deftest ^{:stratum 1} a-path-through-a-link-is-refused-before-any-directory-is-made-test
  (doseq [[label rel kind] [["docs/pull-requests is a link" "docs/pull-requests" :dir]
                            ["docs, a directory further up, is a link" "docs" :dir]
                            ["the file itself is a link" doc :file]]]
    (testing label
      (fx/with-fixture
        (fn [{:keys [repo outside]}]
          (fx/link! repo rel (fx/link-target outside kind))
          (let [before (fx/tree outside)]
            (is (= [:invalid-input doc :symlink] (refused-as (symlink/create-in-repo! repo doc "doc"))))
            (is (= before (fx/tree outside)) "nothing is made or written outside the repo")))))))

(deftest ^{:stratum 1} a-link-the-first-check-misses-is-refused-as-the-file-is-written-test
  (with-redefs [symlink/symlinked? (constantly false)]
    (doseq [[label rel kind] [["at docs/pull-requests, by the recheck once the directories exist"
                               "docs/pull-requests" :dir]
                              ["at the file, by the open, which does not follow it" doc :file]]]
      (testing label
        (fx/with-fixture
          (fn [{:keys [repo outside]}]
            (fx/link! repo rel (fx/link-target outside kind))
            (let [before (fx/tree outside)]
              (is (= [:invalid-input doc :symlink] (refused-as (symlink/create-in-repo! repo doc "doc"))))
              (is (= before (fx/tree outside)) "nothing is written outside the repo"))))))))

(deftest ^{:stratum 1} a-dangling-link-the-first-check-misses-is-refused-as-a-link-test
  (with-redefs [symlink/create-refusal (constantly nil)]
    (fx/with-fixture
      (fn [{:keys [base repo]}]
        (fx/link! repo "docs/pull-requests" (io/file base "gone"))
        (let [before (fx/tree base)]
          (is (= [:invalid-input doc :symlink] (refused-as (symlink/create-in-repo! repo doc "doc"))))
          (is (= before (fx/tree base)) "nothing is made, where the link points or anywhere else"))))))

(deftest ^{:stratum 1} a-path-that-leaves-the-repo-is-refused-test
  (fx/with-fixture
    (fn [{:keys [base repo outside]}]
      (doseq [rel ["docs/../../made/x.md" (str outside "/made/x.md")]]
        (testing rel
          (let [before (fx/tree base)]
            (is (= [:invalid-input rel :outside-repo] (refused-as (symlink/create-in-repo! repo rel "doc"))))
            (is (= before (fx/tree base)) "no directory or file is made, in the repo or outside it")))))))
