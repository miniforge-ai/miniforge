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
(ns ai.miniforge.phase-software-factory.review-input-refusal-test
  "The review interceptor refuses, at run admission, input that declares no
   review scope: the reviewer would refuse the task after every earlier
   phase had run."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.review]
   [ai.miniforge.phase-software-factory.review-task :as review-task]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private planned-files
  "A DAG task's planned files, as the orchestrator passes them on."
  ["components/workflow/src/ai/miniforge/workflow/runner.clj"])

(deftest ^{:stratum 0} input-without-a-review-scope-is-refused-test
  (testing "given no intent scope and no planned files → an :invalid-input anomaly naming the fix"
    (doseq [input [{} {:intent {:type :feature}} {:intent {:scope ["  "]} :files-in-scope []}]]
      (let [refusal (review-task/unscoped-input-refusal input)]
        (is (anomaly/anomaly? refusal))
        (is (= :invalid-input (:anomaly/type refusal)))
        (is (= (messages/t :review/scope-missing) (:anomaly/message refusal)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} input-with-a-review-scope-is-admitted-test
  (testing "given a spec scope → admitted"
    (is (nil? (review-task/unscoped-input-refusal {:intent {:scope ["components/workflow/src"]}}))))
  (testing "given a DAG task's planned files and no spec scope → admitted"
    (is (nil? (review-task/unscoped-input-refusal {:intent {:type :feature}
                                                   :files-in-scope planned-files})))))

(deftest ^{:stratum 1} the-review-interceptor-declares-the-refusal-test
  (testing "given the registered review phase → its interceptor refuses unscoped input"
    (let [refuse (:refuse-input (phase/get-phase-interceptor {:phase :review}))]
      (is (anomaly/anomaly? (refuse {})))
      (is (nil? (refuse {:files-in-scope planned-files}))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.review-input-refusal-test))
