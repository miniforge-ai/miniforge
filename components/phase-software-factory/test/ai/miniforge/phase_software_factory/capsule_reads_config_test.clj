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
(ns ai.miniforge.phase-software-factory.capsule-reads-config-test
  "The capsule read limits come only from config/phase/capsule-reads.edn:
   a missing key or a bad value is refused."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.phase-software-factory.capsule-reads-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-shipped-limits-are-the-ones-loaded
  (testing "given the shipped file → its values, checked, are the ones loaded"
    (is (= (config/load-config-resource sut/config-path) sut/reads))
    (is (pos-int? (:capsule/max-file-bytes sut/reads)))))

(deftest ^{:stratum 0} test-a-missing-key-or-a-bad-value-is-refused
  (testing "given a missing key, or a cap that is not a positive whole number of bytes → refused"
    (doseq [reads [{} {:capsule/max-file-bytes 0} {:capsule/max-file-bytes -1}
                   {:capsule/max-file-bytes 1.5} {:capsule/max-file-bytes "16777216"}
                   {:capsule/max-file-bytes nil}]]
      (is (thrown? Exception (sut/configured-reads reads)) (pr-str reads)))))

(deftest ^{:stratum 0} test-a-cap-past-the-largest-java-array-is-refused
  (testing "given a cap of Integer/MAX_VALUE → taken"
    (is (= {:capsule/max-file-bytes (long Integer/MAX_VALUE)}
           (sut/configured-reads {:capsule/max-file-bytes (long Integer/MAX_VALUE)}))))
  (testing "given a cap one past Integer/MAX_VALUE, or Long/MAX_VALUE → refused"
    (doseq [cap [(inc (long Integer/MAX_VALUE)) Long/MAX_VALUE]]
      (is (thrown? Exception (sut/configured-reads {:capsule/max-file-bytes cap})) (str cap)))))
