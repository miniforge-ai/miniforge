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
(ns ai.miniforge.gate.timeouts-config-test
  "The gates' read deadlines come only from config/gate/timeouts.edn: a
   missing key or a bad value is refused."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.timeouts-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-shipped-deadlines-are-the-ones-loaded
  (testing "given the shipped file → its values, checked, are the ones loaded"
    (is (= (config/load-config-resource sut/config-path) sut/timeouts))
    (is (pos-int? (:gate/capsule-read-timeout-ms sut/timeouts)))))

(deftest ^{:stratum 0} test-a-missing-key-or-a-bad-value-is-refused
  (testing "given a missing key, or a deadline that is not a positive whole number of milliseconds → refused"
    (doseq [timeouts [{} {:gate/capsule-read-timeout-ms 0} {:gate/capsule-read-timeout-ms -1}
                      {:gate/capsule-read-timeout-ms 1.5} {:gate/capsule-read-timeout-ms "60000"}
                      {:gate/capsule-read-timeout-ms nil}]]
      (is (thrown? Exception (sut/configured-timeouts timeouts)) (pr-str timeouts)))))
