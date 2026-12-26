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
(ns ai.miniforge.gate.git-failed-read-test
  "An error a failed or unfinished read made is marked
   :check/from-failed-read where the read fails, and a check that has a
   call end without exiting keeps only its unmarked errors beside the
   unfinished one. Reads are stubbed; nothing runs."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [ended exited host-ctx]]
            [ai.miniforge.gate.lint.base :as base]
            [ai.miniforge.gate.lint.check :as check]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references.check :as stale]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} finding-check
  "A check that reads `git slow` first, then denies with ERRORS."
  [errors]
  (fn [_artifact ctx]
    (git-change/run ctx ["git" "slow"])
    {:passed? false :errors errors}))

(defn- ^{:stratum 0} types
  "The types of RESULT's errors, in order."
  [result]
  (mapv :type (:errors result)))

(def ^{:stratum 0} uncovered {:type :lint-uncovered :files ["b.txt"]})

(def ^{:stratum 0} from-failed-read {:type :lint-run :check/from-failed-read true})

(deftest ^{:stratum 0} test-lint-marks-the-errors-a-failed-read-made
  (let [lint (fn [decl changed]
               (with-redefs [git-change/resolve-base (constantly "base")
                             declaration/declaration (constantly decl)
                             declaration/changed-paths (constantly changed)]
                 (map :check/from-failed-read (:errors (check/check-lint {} host-ctx)))))]
    (testing "given the changed files cannot be listed → the unlisted-changes error is marked"
      (is (= [true] (lint {:status :declared :linters [] :required? true} nil))))
    (testing "given a declaration git cannot read → marked; given an invalid one → not"
      (is (= [true] (lint {:status :unreadable} ["a.clj"])))
      (is (= [nil] (lint {:status :invalid :errors ["bad"]} ["a.clj"])))))
  (let [outcome (fn [export listed]
                  (with-redefs [git-change/run (constantly listed)
                                command/run-linter (constantly (exited 0 ""))]
                    (:check/from-failed-read
                     (base/outcome host-ctx "base" (delay export) {:id :kondo :command ["clj-kondo"]} ["src/a.clj"]
                                   (exited 1 "src/a.clj:1:1: bad")))))]
    (testing "given a linter's findings and no base export → its error is marked"
      (is (true? (outcome nil "100644 blob 0123\tsrc/a.clj"))))
    (testing "given a base listing git cannot read → marked"
      (is (true? (outcome {:tree "/t"} nil))))
    (testing "given the base exported and listed → not marked"
      (is (nil? (outcome {:tree "/t"} "100644 blob 0123\tsrc/a.clj"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-an-unfinished-check-keeps-only-what-completed-reads-found
  (let [slow (fn [argv _] (if (some #{"slow"} argv) (ended :timed-out) (exited 0 "")))
        run  (fn [check] (with-redefs [subprocess/run-bounded slow]
                           (git-change/checked check :lint-git-unfinished :lint/git-unfinished {} host-ctx)))]
    (testing "given an unfinished read, an unmarked and a marked error → the unfinished error and the unmarked one"
      (is (= [:lint-git-unfinished :lint-uncovered] (types (run (finding-check [uncovered from-failed-read]))))))
    (testing "given an unfinished read and only marked errors → the unfinished error alone"
      (is (= [:lint-git-unfinished] (types (run (finding-check [from-failed-read]))))))
    (testing "given a check marked per run whose read did not finish → the unfinished error alone"
      (is (= [:lint-git-unfinished]
             (types (run (partial git-change/marked-per-run (finding-check [{:type :stale-reference}])))))))
    (testing "given stale-references, as registered, finding a reference while a read does not finish → the unfinished error alone"
      (with-redefs [stale/check-stale-references (finding-check [{:type :stale-reference}])
                    subprocess/run-bounded slow]
        (is (= [:stale-references-git-unfinished] (types ((:check (registry/get-gate :stale-references)) {} host-ctx))))))
    (testing "given a check marked per run whose reads finished → its error, unmarked"
      (with-redefs [subprocess/run-bounded (constantly (exited 0 ""))]
        (is (= [{:type :stale-reference}]
               (:errors (git-change/checked (partial git-change/marked-per-run (finding-check [{:type :stale-reference}]))
                                            :lint-git-unfinished :lint/git-unfinished {} host-ctx))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
