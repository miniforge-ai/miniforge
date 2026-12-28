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
(ns ai.miniforge.pr-lifecycle.fix-spec-config-test
  "The comment-fix spec's diff cap comes from
   config/pr-lifecycle/fix-spec.edn, with a fallback only for a missing
   key."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.pr-lifecycle.fix-spec-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private cap-key :pr-lifecycle/fix-spec-max-diff-bytes)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-configured-cap-is-used
  (testing "given a cap in the config → that cap"
    (is (= 1234 (sut/configured-max-diff-bytes {cap-key 1234}))))
  (testing "given the shipped file → the cap loaded is the file's value"
    (is (= (get (config/load-config-resource sut/config-path) cap-key) sut/max-diff-bytes))))

(deftest ^{:stratum 1} test-the-cap-is-read-when-the-namespace-loads
  (testing "given a config resource holding 777 as the namespace loads → max-diff-bytes is 777"
    (try
      (with-redefs [config/load-config-resource (constantly {cap-key 777})]
        (require 'ai.miniforge.pr-lifecycle.fix-spec-config :reload))
      (is (= 777 sut/max-diff-bytes))
      (finally
        (require 'ai.miniforge.pr-lifecycle.fix-spec-config :reload))))
  (testing "given a reload from the shipped file → the file's value again"
    (is (= (get (config/load-config-resource sut/config-path) cap-key) sut/max-diff-bytes))))

(deftest ^{:stratum 1} test-a-missing-key-falls-back-and-a-bad-value-throws
  (testing "given no key → the fallback"
    (is (= sut/default-max-diff-bytes (sut/configured-max-diff-bytes {}))))
  (testing "given a value that is not a positive whole number of bytes → refused"
    (doseq [bad [0 -1 1.5 "65536" nil]]
      (is (thrown? Exception (sut/configured-max-diff-bytes {cap-key bad})) (pr-str bad)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
