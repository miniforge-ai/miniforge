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
(ns ai.miniforge.agent.reviewer.window-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.window :as window]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private effective-window
  "Effective window for `char-count-estimate`: a system and user prompt fit
   while their combined length stays under 10 characters."
  10)

(defn- ^{:stratum 0} char-count-estimate
  "Stand-in for `llm/prompt-size-telemetry`: one token per character."
  [system user-prompt]
  {:estimated-input-tokens (+ (count system) (count user-prompt))})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-prompt-fits-strictly-below-the-window
  (with-redefs [llm/prompt-size-telemetry char-count-estimate]
    (testing "given an estimate below the window → it fits"
      (is (true? (window/fits-effective-window? "sys" "user" effective-window))))
    (testing "given an estimate equal to the window → it does not fit"
      (is (false? (window/fits-effective-window? "system" "user" effective-window))))
    (testing "given no window → it fits"
      (is (true? (window/fits-effective-window? "system" "user" nil))))))

(deftest ^{:stratum 1} test-longest-prefix-that-fits
  (with-redefs [llm/prompt-size-telemetry char-count-estimate]
    (testing "given more text than room → the longest prefix that fits"
      (is (= 5 (window/max-fitting-prefix-length "sys" "abcdefghij" "u" effective-window))))
    (testing "given no room beside the base system → 0"
      (is (zero? (window/max-fitting-prefix-length "system---" "abc" "u" effective-window))))))
