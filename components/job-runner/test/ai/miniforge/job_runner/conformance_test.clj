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
(ns ai.miniforge.job-runner.conformance-test
  "The conformance suite passes a runner that keeps every guarantee, and
   fails each runner that breaks one."
  (:require
   [ai.miniforge.job-runner.fake-runner :as fake]
   [ai.miniforge.job-runner.interface :as job-runner]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} check-ids
  #{:shutdown/after-every-run-ends-names-nothing :start/answers-the-run-id
    :run/claims-then-finishes-once-with-the-outcome :run/runs-under-the-run-id-with-the-inputs
    :claim/unheld-claim-runs-nothing-and-ends :start/past-capacity-is-refused-and-never-claimed
    :start/a-queued-or-running-run-is-refused-and-runs-once :shutdown/drops-queued-and-names-unfinished
    :shutdown/leaves-taken-runs-claimed-without-an-outcome :shutdown/refuses-new-starts
    :shutdown/taken-runs-still-record-their-outcome :shutdown/dropped-and-refused-runs-never-claimed})

(def ^{:stratum 0} breakages
  "Each guarantee the fake can break, and the check that must fail for it."
  {:ignores-claims :claim/unheld-claim-runs-nothing-and-ends
   :runs-on-nil :claim/unheld-claim-runs-nothing-and-ends
   :starts-twice :start/a-queued-or-running-run-is-refused-and-runs-once
   :unbounded :start/past-capacity-is-refused-and-never-claimed
   :keeps-queued :shutdown/drops-queued-and-names-unfinished
   :accepts-after-shutdown :shutdown/refuses-new-starts
   :finishes-twice :run/claims-then-finishes-once-with-the-outcome})

(defn ^{:stratum 0} ids
  "Every check's id, and the ids of the checks that failed, for the fake
   runner with the guarantees `breaks` names broken."
  [breaks]
  (let [checks (job-runner/check-adapter (assoc fake/shape :build #(fake/runner % breaks)))]
    [(set (map :check/id checks)) (set (map :check/id (remove :check/passed? checks)))]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-suite-passes-keepers-and-fails-breakers
  (testing "given a runner that keeps every guarantee → every check passes"
    (is (= [check-ids #{}] (ids #{}))))
  (testing "given a runner that breaks one guarantee → the check for it fails"
    (doseq [[broken check-id] breakages]
      (is (contains? (second (ids #{broken})) check-id) (str broken)))))
