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
(ns ai.miniforge.policy-pack.detection.matching-test
  "find-matches reports where on the line the pattern matched."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.policy-pack.detection.matching :as sut]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} find-matches-reports-the-match-column
  (testing "given a word-bounded pattern whose text appears earlier inside a longer word → the column of the real match"
    (is (= [{:match "foo" :line 1 :column 8 :context "foobar foo"}]
           (sut/find-matches #"\bfoo\b" "foobar foo" 0))))
  (testing "given a lookbehind that skips the first occurrence → the column of the second"
    (is (= 13 (:column (first (sut/find-matches #"(?<=key=)abc" "abc and key=abc" 0))))))
  (testing "given a pattern with groups → the whole match and its column"
    (is (= {:match "id: 42" :column 3}
           (select-keys (first (sut/find-matches #"id: (\d+)" "  id: 42" 0)) [:match :column]))))
  (testing "given matches on two lines → one entry per line, 1-indexed"
    (is (= [[1 1] [3 5]]
           (mapv (juxt :line :column) (sut/find-matches "TODO" "TODO a\nb\nc   TODO" 0))))))
