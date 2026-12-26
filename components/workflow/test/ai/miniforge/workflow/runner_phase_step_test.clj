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
(ns ai.miniforge.workflow.runner-phase-step-test
  "`ran-phase-rate-limit-message`: the rate-limit text of the phase that
   ran is read only while the run goes on. A run the step ended keeps
   its outcome, whatever the phase's error says."
  (:require
   [ai.miniforge.workflow.runner-phase-step :as phase-step]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private rate-limit-text
  "429 Too Many Requests: rate limit exceeded")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rate-limit-message
  "The rate-limit text the step reads after :implement ran with
   `rate-limit-text` as its error, in a run of STATUS, not stopped."
  [status]
  (#'phase-step/ran-phase-rate-limit-message
   :implement
   {:execution/status        status
    :execution/phase-results {:implement {:error {:message rate-limit-text}}}}
   nil))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-phases-rate-limit-text-is-read-only-while-the-run-goes-on
  (testing "given a run that goes on → the phase's rate-limit text"
    (is (= rate-limit-text (rate-limit-message :running))))
  (doseq [status [:completed :completed-with-warnings :failed]]
    (testing (str "given a run the step ended " status " → no rate-limit text")
      (is (nil? (rate-limit-message status))))))
