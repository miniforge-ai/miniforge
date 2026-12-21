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
(ns ai.miniforge.failure-classifier.external-patterns-test
  "How the external error-pattern table attributes the Claude CLI's limit
   notices."
  (:require
   [ai.miniforge.failure-classifier.interface :as fc]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} claude-cli-limit-notices-are-provider-rate-limits-test
  (doseq [notice ["You've hit your limit · resets 7pm (America/Los_Angeles)"
                  "You've hit your weekly limit · resets Dec 13, 3pm (UTC)"]]
    (testing notice
      (is (= {:failure/source :external-provider
              :dependency/class :rate-limit
              :dependency/retryability :retryable}
             (select-keys (fc/classify-record {:error/message notice})
                          [:failure/source :dependency/class :dependency/retryability]))))))
