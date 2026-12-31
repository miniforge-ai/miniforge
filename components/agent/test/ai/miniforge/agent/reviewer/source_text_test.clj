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
(ns ai.miniforge.agent.reviewer.source-text-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.source-text :as text]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private config-key ":config/key")

(deftest ^{:stratum 0} quoted-in-test
  (testing "the parts a quote keeps appear in order"
    (is (text/quoted-in? "(f a b c))" "(f a … c"))
    (is (not (text/quoted-in? "(f c b a)" "(f a ... c"))))
  (testing "a part does not start or end inside a longer symbol"
    (is (not (text/quoted-in? "(run-checks ctx)" "(run)")))
    (is (not (text/quoted-in? "(prerun ctx)" "run ctx")))
    (is (text/quoted-in? "(core/run! ctx)" "run! ctx")))
  (testing "a quote of nothing but an elision holds nothing"
    (is (not (text/quoted-in? "(f a)" "...")))))

(deftest ^{:stratum 0} spans-test
  (testing "a quote's parts match in order, across any whitespace, closing parens left out"
    (is (= [[0 10]] (text/spans "(f a\n  b c)" "(f a b c)")))
    (is (= [[0 8]] (text/spans "(f a b c)" "(f a … c")))
    (is (empty? (text/spans "(f c b a)" "(f a ... c"))))
  (testing "each match of the quote is a stretch"
    (is (= [[0 4] [6 10]] (text/spans "(g x) (g x)" "(g x"))))
  (testing "a quote of nothing but an elision matches nothing"
    (is (empty? (text/spans "(f a)" "...")))))

(deftest ^{:stratum 0} places-test
  (testing "a reader's 1-based place becomes indexes into the text"
    (is (= [0 3 6] (text/line-starts "ab\ncd\n")))
    (is (= [3 5] (text/offsets [0 3] {:row 2 :col 1 :end-row 2 :end-col 3}))))
  (testing "a place is within a span only when it lies wholly inside it"
    (is (text/within? [[0 4]] [1 3]))
    (is (not (text/within? [[0 4]] [3 5])))))

(deftest ^{:stratum 0} word-in-test
  (is (text/word-in? "x = run(y)" "run"))
  (is (not (text/word-in? "prerun(y)" "run")))
  (is (not (text/word-in? "run_all(y)" "run"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} uses-test
  (testing "a keyword is used only whole"
    (is (text/uses? "(get m :config/key)" config-key))
    (is (not (text/uses? "(get m :config/key-id)" config-key)))
    (is (not (text/uses? "(get m ::config/key)" config-key))))
  (testing "a name after an alias is used; one inside a longer name is not"
    (is (text/uses? "(core/run! ctx)" "run!"))
    (is (not (text/uses? "(run!-all ctx)" "run!")))))

(deftest ^{:stratum 1} bare-name-test
  (is (= "run!" (text/bare-name "core/run!")))
  (is (= config-key (text/bare-name config-key))))
