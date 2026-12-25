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
(ns ai.miniforge.gate.lint.command-test
  "How often a declared linter runs, through a stand-in executor: again
   while it is stopped at its deadline, and once when it ends any other
   way."
  (:require [ai.miniforge.gate.lint.capsule :as capsule]
            [ai.miniforge.gate.lint.command :as sut]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timed-out
  "An executor's result for a command stopped at its deadline."
  {:ok? true :timed-out? true :data {:exit-code 124 :stdout "partial" :stderr ""}})

(def ^{:stratum 0} not-run
  "An executor's result for a command it could not run."
  {:ok? false :error {:message "no such container"}})

(defn ^{:stratum 0} exited
  "An executor's result for a linter that exited with CODE."
  [code]
  {:ok? true :data {:exit-code code :stdout "" :stderr capsule/ended-mark}})

(defn ^{:stratum 0} run-against
  "[outcome runs] of a linter declared with EXTRA, whose runs end as RESULTS
   say, in order, the last again for every run after."
  [results extra]
  (let [runs   (atom 0)
        exec!  (fn [& _] (get results (dec (swap! runs inc)) (peek results)))
        linter (merge {:id :x :command ["x"]} extra)
        run    (sut/run-linter {:execution/execute-fn exec!} linter ["a.clj"])]
    [(get run :outcome) @runs]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-linter-stopped-at-its-deadline-runs-again
  (testing "given one run past the deadline → the next one's outcome counts"
    (is (= [:exited 2] (run-against [timed-out (exited 0)] {}))))
  (testing "given every run past the deadline → timed out, after the default number of runs"
    (is (= [:timed-out sut/default-max-runs] (run-against [timed-out] {}))))
  (testing "given a declaration that names :max-runs → that many"
    (is (= [:timed-out 1] (run-against [timed-out] {:max-runs 1})))))

(deftest ^{:stratum 1} test-any-other-ending-runs-a-linter-once
  (doseq [[said ending result] [["findings" :exited (exited 1)]
                                ["its own exit 124, before the deadline" :exited (exited 124)]
                                ["a failure to start" :not-started not-run]]]
    (testing (str "given " said " → one run")
      (is (= [ending 1] (run-against [result] {}))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.gate.lint.command-test))
