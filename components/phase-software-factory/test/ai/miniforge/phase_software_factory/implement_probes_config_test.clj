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
(ns ai.miniforge.phase-software-factory.implement-probes-config-test
  "Implement's probe deadline comes only from
   config/phase/implement-probes.edn: a missing key or a bad value is
   refused."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.phase-software-factory.implement-probes-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-shipped-deadline-is-the-one-loaded
  (testing "given the shipped file → its value, checked, is the one loaded"
    (is (= (config/load-config-resource sut/config-path) sut/probes))
    (is (pos-int? (:implement/capsule-git-timeout-ms sut/probes)))))

(deftest ^{:stratum 0} test-a-missing-or-bad-deadline-is-refused
  (testing "given a deadline of 1 ms → taken"
    (is (= {:implement/capsule-git-timeout-ms 1} (sut/configured-probes {:implement/capsule-git-timeout-ms 1}))))
  (testing "given no deadline, or one that is not a positive whole number → refused"
    (doseq [probes (cons {} (map #(hash-map :implement/capsule-git-timeout-ms %) [0 -1 1.5 "60000" nil]))]
      (is (thrown? Exception (sut/configured-probes probes)) (pr-str probes)))))
