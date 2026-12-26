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

(def ^{:stratum 0} limits
  "A capsule-reads.edn with every limit set, so each case below is refused
   for the one key it changes."
  {:capsule/max-file-bytes 16 :capsule/max-total-bytes 64 :capsule/max-files 4})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-shipped-limits-are-the-ones-loaded
  (testing "given the shipped file → its values, checked, are the ones loaded"
    (is (= (config/load-config-resource sut/config-path) sut/reads))
    (is (= (set (keys limits)) (set (keys sut/reads))))
    (is (every? pos-int? (vals sut/reads)))))

(deftest ^{:stratum 1} test-a-missing-key-or-a-bad-value-is-refused
  (testing "given every limit set → taken"
    (is (= limits (sut/configured-reads limits))))
  (testing "given a missing key, or a limit that is not a positive whole number → refused"
    (doseq [k (keys limits)
            reads (cons (dissoc limits k)
                        (map #(assoc limits k %) [0 -1 1.5 "16777216" nil]))]
      (is (thrown? Exception (sut/configured-reads reads)) (pr-str reads)))))

(deftest ^{:stratum 1} test-a-limit-past-the-largest-java-array-is-refused
  (doseq [k (keys limits)]
    (testing (str "given " k " of Integer/MAX_VALUE → taken")
      (is (= (assoc limits k (long Integer/MAX_VALUE))
             (sut/configured-reads (assoc limits k (long Integer/MAX_VALUE))))))
    (testing (str "given " k " one past Integer/MAX_VALUE, or Long/MAX_VALUE → refused")
      (doseq [limit [(inc (long Integer/MAX_VALUE)) Long/MAX_VALUE]]
        (is (thrown? Exception (sut/configured-reads (assoc limits k limit))) (str k " " limit))))))
