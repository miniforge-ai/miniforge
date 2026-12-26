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
(ns ai.miniforge.gate.lint.finding-test
  "Which linter endings a gate error marks as a check that never finished,
   with a reason that leaves out the linter's own output."
  (:require [ai.miniforge.gate.lint.finding :as sut]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} printed
  "A linter's output that names a rate limit, which no phase may read as
   the model's."
  "API rate limit exceeded")

(def ^{:stratum 0} killed-exit
  "The exit code of a run SIGKILL ended, as an out-of-memory kill does: 128 plus 9."
  137)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} error-for
  "The gate error for a linter whose run ended with OUTCOME, exiting EXIT."
  ([outcome] (error-for outcome 1))
  ([outcome exit]
   (sut/run-error sut/lint-kind {:id :x :command ["x"]} ["a.clj"]
                  {:outcome outcome :exit exit :out printed :err "" :timeout-ms 1000})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-linter-that-never-finished-is-marked
  (doseq [[outcome said] {:timed-out   "did not finish within 1000 ms"
                          :interrupted "was interrupted"
                          :not-started "could not start"}]
    (testing (str "given " outcome " → marked, with the reason and not the output")
      (let [{:keys [message] :check/keys [unfinished]} (error-for outcome)]
        (is (str/includes? unfinished said))
        (is (not (str/includes? unfinished printed)))
        (is (str/includes? message printed) "the message still shows the output")))))

(deftest ^{:stratum 2} test-a-linter-a-signal-ended-is-marked
  (testing "given an exit a signal ended → marked, with the exit and not the output"
    (let [{:keys [message] :check/keys [unfinished]} (error-for :exited killed-exit)]
      (is (str/includes? unfinished (str killed-exit)))
      (is (not (str/includes? unfinished printed)))
      (is (str/includes? message printed) "the message still shows the output")))
  (testing "given the exit just below a signal's → its findings are the code's"
    (is (nil? (:check/unfinished (error-for :exited (dec sut/first-signal-exit)))))))

(deftest ^{:stratum 2} test-a-linter-that-reported-is-not-marked
  (doseq [outcome [:exited :overflowed]]
    (testing (str "given " outcome " → its findings are the code's")
      (is (nil? (:check/unfinished (error-for outcome)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.gate.lint.finding-test))
