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
(ns ai.miniforge.gate.unfinished-repair-integration-test
  "How the implement phase reads a denial `git-change/checked` makes when
   a check's read did not finish: errors a completed read found still ask
   for a repair, and a denial of only the unfinished error and marked ones
   is unfinished. The gate's reads are stubbed; nothing runs, and the
   checkout is its repository's top."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [at-top]]
            [ai.miniforge.phase.interface.gate :as phase-gate]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-an-unfinished-check-asks-for-repair-only-of-what-it-found
  (let [denial (fn [errors]
                 (with-redefs [subprocess/run-bounded (at-top (constantly {:outcome :timed-out :out "" :err ""}))]
                   (git-change/checked (fn [_ ctx] (git-change/run ctx ["git" "slow"]) {:passed? false :errors errors})
                                       :lint-git-unfinished :lint/git-unfinished {} {:execution/worktree-path "/w"})))
        failures (fn [d] [{:gate :lint :errors (:errors d)}])]
    (testing "given uncovered paths a completed read found, beside a linter error a timed-out base export marked → no unfinished reason, and the repair names the uncovered paths"
      (let [d (denial [{:type :lint-uncovered :files ["b.txt"]} {:type :lint-run :check/from-failed-read true}])]
        (is (nil? (phase-gate/unfinished-reason {:phase/gate-failures (failures d)})))
        (is (= [[:lint-uncovered ["b.txt"]]]
               (mapv (juxt :type :files) (mapcat :errors (phase-gate/code-failures (failures d))))))))
    (testing "given an unfinished listing whose only error is marked → an unfinished reason, on which implement ends :implement/check-unfinished"
      (is (string? (phase-gate/unfinished-reason
                    {:phase/gate-failures (failures (denial [{:type :lint-unlisted-changes
                                                              :check/from-failed-read true}]))}))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
