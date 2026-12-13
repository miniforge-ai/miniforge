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
(ns ai.miniforge.job-contract.spelling-test
  "Wire spelling of instants: an ISO-8601 UTC string reads as the instant
   it names; any other value comes back unchanged, for validation to refuse."
  (:require
   [ai.miniforge.job-contract.spelling :as spelling]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-instants-read-strictly
  (testing "given an ISO-8601 UTC string → the instant it names"
    (let [text "2026-12-10T09:30:00.123456Z"]
      (is (= (Instant/parse text) (spelling/->instant text)))
      (is (spelling/instant? (spelling/->instant text)))))
  (testing "given an impossible date, no zone or a number → the value unchanged"
    (doseq [value ["2026-02-30T09:30:00Z" "2026-12-10T09:30:00" 1765359000]]
      (is (= value (spelling/->instant value)) (pr-str value)))))
