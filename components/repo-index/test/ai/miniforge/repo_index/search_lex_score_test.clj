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
(ns ai.miniforge.repo-index.search-lex-score-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.repo-index.search-lex-score :as lex-score]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-idf-is-bm25-s-and-above-zero-for-a-term-in-every-document
  (let [idf @#'lex-score/idf]
    (testing "given a term in 2 of 3 documents → ln(1 + 1.5 / 2.5) = ln 1.6"
      (is (< (abs (- (Math/log 1.6) (idf 3 2))) 1e-12)))
    (testing "given a term in all 3 of 3 documents → ln(1 + 0.5 / 3.5) = ln(8 / 7), above 0"
      (is (< (abs (- (Math/log (/ 8.0 7.0)) (idf 3 3))) 1e-12))
      (is (pos? (idf 3 3))))))
