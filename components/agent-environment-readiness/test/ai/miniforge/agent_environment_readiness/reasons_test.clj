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
(ns ai.miniforge.agent-environment-readiness.reasons-test
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment-readiness.reasons :as reasons]
   [clojure.test :refer [deftest is]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} precedence
  [:reason/policy-refused :reason/image-architecture-mismatch :reason/job-failed
   :reason/service-without-endpoints :reason/dependency-unready :reason/check-failed :reason/readiness-timeout
   :reason/command-failed])

(deftest ^{:stratum 0} test-exit-codes-are-unique-and-nonzero
  (let [codes (map :reason/exit-code (readiness/reasons))]
    (is (apply distinct? codes))
    (is (every? pos-int? codes)))
  (is (m/validate reasons/ReasonTable (readiness/reasons)))
  (is (not (m/validate reasons/ReasonTable (assoc-in (readiness/reasons) [1 :reason/exit-code] 80))))
  (is (not (m/validate reasons/ReasonTable (assoc-in (readiness/reasons) [0 :reason/exit-code] 0)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-reasons-come-in-precedence-order-with-codes-80-to-87
  (is (= (map vector precedence (range 80 88)) (map (juxt :reason/key :reason/exit-code) (readiness/reasons)))))
