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
(ns ai.miniforge.job-runner.conformance-scenario-test
  (:require
   [ai.miniforge.job-runner.conformance-scenario :as sc]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-within-wakes-on-a-change
  (testing "given a predicate that holds now, that a later change makes hold, or that never holds → true, true, false"
    (let [changed (atom 0) checks (atom 0)
          ;; The first check never holds and makes the change, so only the
          ;; watch can see it.
          later #(let [n (swap! checks inc)]
                   (when (= 1 n) (future (swap! changed inc)))
                   (and (< 1 n) (pos? @changed)))]
      (is (= [true true false {}]
             [(sc/within (atom 0) (constantly true) 0) (sc/within changed later sc/patience-ms)
              (sc/within (atom 0) (constantly false) 0) (.getWatches ^clojure.lang.IRef changed)])))))
