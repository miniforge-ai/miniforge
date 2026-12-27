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
(ns ai.miniforge.gate.capabilities.violation-test
  "What a gate's denial says as a capability violation when some or all of
   its errors are those of checks that never finished."
  (:require [ai.miniforge.gate.capabilities.violation :as sut]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unfinished
  "The error of a check that never finished, for REASON. Its message also
   holds the output it had written."
  [reason]
  {:message (str reason "\npartial output") :check/unfinished reason})

(def ^{:stratum 0} finding
  "An error about the code."
  {:message "a.clj:1:1: bad form"})

(defn ^{:stratum 0} violation-of
  "The violation for a lint gate that denied with ERRORS."
  [errors]
  (sut/gate-result->violation :lint {:passed? false :errors errors} {:artifact/path "a.clj"}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-denial-by-unfinished-checks-alone-keeps-their-reasons
  (testing "given only checks that never finished → each reason, without any output"
    (is (= "x was stopped. y could not start."
           (:check/unfinished
            (violation-of [(unfinished "x was stopped.") (unfinished "y could not start.")]))))))

(deftest ^{:stratum 1} test-a-denial-with-a-finding-is-about-the-finding
  (testing "given a finding after a check that never finished → no mark, and the message names the finding"
    (let [violation (violation-of [(unfinished "x was stopped.") finding])]
      (is (not (contains? violation :check/unfinished)))
      (is (str/includes? (:message violation) (:message finding)))
      (is (not (str/includes? (:message violation) "x was stopped.")))))
  (testing "given a denial that gives no error → no mark"
    (is (not (contains? (violation-of []) :check/unfinished)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.gate.capabilities.violation-test))
