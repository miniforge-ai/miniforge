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
(ns ai.miniforge.gate.policy-pack.placement-test
  (:require [ai.miniforge.gate.policy-pack.placement :as placement]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private lines
  "A file with forms on lines 1, 3, 5, 7 and 8, where lines 5 and 7 hold
   the same `(def c 3)`."
  ["(def a 1)" "" "(def b 2)" "" "(def c 3)" "" "(def c 3)" "(def d 4)"])

(deftest ^{:stratum 0} span-covers-a-line-of-the-set-test
  (is (true? (placement/span-covers? #{4 9} [3 5])))
  (is (true? (placement/span-covers? #{5} [5 5])) "a one-line span")
  (is (false? (placement/span-covers? #{2 6} [3 5])) "lines on either side")
  (is (false? (placement/span-covers? #{nil} [3 5])) "no line"))

(deftest ^{:stratum 0} a-quote-with-an-elision-is-elided-test
  (is (true? (placement/elided? {:current "(defn a\n  []\n  ...)"})))
  (is (true? (placement/elided? {:current "(def a …"})))
  (is (false? (placement/elided? {:current "(def a 1)"})))
  (is (false? (placement/elided? {:current "(def c ... (def d 4)"})) "code after the ellipsis")
  (is (false? (placement/elided? {})) "no quote"))

(deftest ^{:stratum 0} a-quote's-whole-first-line-is-matched-before-its-prefix-test
  (let [file ["(def s (str \"a...\" x))" "(def t (str \"a\" y))"]]
    (is (= 1 (placement/placed-line file {:line 2 :current "(str \"a...\" x)"} #{}))
        "the file holds a literal ellipsis on the line before the cited one")))

(deftest ^{:stratum 0} a-cut-quote-does-not-move-a-finding-off-the-edited-forms-test
  (let [file ["(def a 1)" "  :x" "  :y"]]
    (doseq [current ["(def ... 9)" "(def ...)"]]
      (testing current
        (is (= 1 (placement/placed-line file {:line 3 :current current} #{})) "no form edited")
        (is (= 1 (placement/placed-line file {:line 3 :current current} #{1 2 3})) "within the edited form")
        (is (= 3 (placement/placed-line file {:line 3 :current current} #{2 3})) "off the edited lines")
        (is (= 1 (placement/placed-line file {:line 3 :current current} #{1})) "onto the edited lines")))
    (is (= 1 (placement/placed-line file {:line 3 :current "(def a 1)"} #{2 3}))
        "a first line quoted in full still moves it")
    (is (= 3 (placement/placed-line ["(def s (str \"a...\" x))" "  :x" "  :y"]
                                    {:line 3 :current "(def s (str \"a...\" x))"} #{2 3}))
        "a first line with an ellipsis in it, even one the file holds")))

(deftest ^{:stratum 0} a-quote-with-an-elision-before-its-last-line-is-gapped-test
  (is (placement/gapped? {:current "(try (f) ...\n(catch Exception e ...))"}))
  (is (placement/gapped? {:current "(defn b\n  ...\n  2)"}))
  (is (not (placement/gapped? {:current "(try\n  (f)\n  (catch Exception e ...))\n"})))
  (is (not (placement/gapped? {:current "(defn a ... 10)\n(defn b"})) "code after it: not an elision")
  (is (not (placement/gapped? {:current "(def a 1)"})))
  (is (not (placement/gapped? {}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} placed
  "The line `placement/placed-line` places a finding at LINE quoting
   CURRENT on in `lines`, where the change edits no form."
  [line current]
  (placement/placed-line lines {:line line :current current} #{}))

(deftest ^{:stratum 1} quote-spans-are-every-run-holding-the-quote-test
  (testing "one line, held twice"
    (is (= [[5 5] [7 7]] (placement/quote-spans lines {:current "(def c 3)"}))))
  (testing "several lines, held in order, trimmed and with a trailing elision dropped"
    (is (= [[7 8]] (placement/quote-spans lines {:current "(def c 3)\n(def d 4)"})))
    (is (= [[7 8]] (placement/quote-spans lines {:current "  (def c 3)\n  (def d …"}))))
  (testing "several lines quoted on one line, as a judge may quote a form"
    (is (= [[7 8]] (placement/quote-spans lines {:current "(def c 3) (def d 4)"})))
    (is (= [[7 8]] (placement/quote-spans lines {:current "3)   (def d …"})))
    (is (= [[3 5]] (placement/quote-spans lines {:current "(def b 2) (def c 3)"}))
        "across a blank line"))
  (testing "an elision followed only by closing brackets is dropped with them"
    (is (= [[7 8]] (placement/quote-spans lines {:current "(def c 3)\n(def d ...)"})))
    (is (= [[7 8]] (placement/quote-spans lines {:current "(def c 3) (def d …)"}))))
  (testing "an elision that is not the quote's last, held both line for line and on one line"
    (is (= [[1 2] [4 4]]
           (placement/quote-spans ["(try (f)" "(catch Exception e" "  nil))" "(try (f) (catch Exception e" "  2))"]
                                  {:current "(try (f) ...\n(catch Exception e ...))"}))))
  (testing "nothing held, or nothing quoted"
    (is (empty? (placement/quote-spans lines {:current "(def c 3)\n(def a 1)"})))
    (is (empty? (placement/quote-spans lines {:current "(def x 9)"})))
    (is (empty? (placement/quote-spans lines {:current "(def c ... (def d 4)"}))
        "code after an elision is kept")
    (is (empty? (placement/quote-spans lines {})))
    (is (empty? (placement/quote-spans lines {:current "(def d 4) (def a 1)"})))
    (is (empty? (placement/quote-spans lines {:current "\n"})))
    (is (empty? (placement/quote-spans lines {:current "…"})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-finding-on-its-quoted-line-stays-test
  (is (= 3 (placed 3 "(def b 2)")))
  (is (= 3 (placed 3 "(def"))
      "the cited line holds the quote, though other near lines do too"))

(deftest ^{:stratum 2} a-finding-moves-to-the-near-line-it-quotes-test
  (testing "one line away, either way"
    (is (= 1 (placed 2 "(def a 1)")) "the blank line after the quoted form")
    (is (= 3 (placed 2 "(def b 2)")) "the blank line before the quoted form"))
  (testing "two lines away"
    (is (= 1 (placed 3 "(def a 1)")))
    (is (= 8 (placed 6 "(def d 4)"))))
  (testing "the nearest of the lines that hold the quote"
    (is (= 7 (placed 8 "(def c 3)")))))

(deftest ^{:stratum 2} a-finding-whose-quote-is-not-near-stays-test
  (is (= 8 (placed 8 "(def a 1)")) "seven lines away")
  (is (= 4 (placed 4 "(def x 9)")) "on no line")
  (is (= 6 (placed 6 "(def c 3)")) "on two lines equally near"))

(deftest ^{:stratum 2} the-quote's-first-line-is-matched-test
  (is (= 1 (placed 2 "  (def a 1)  ")) "trimmed")
  (is (= 1 (placed 2 "(def a...")) "a trailing elision dropped")
  (is (= 1 (placed 2 "(def a …")) "a trailing ellipsis character dropped")
  (is (= 1 (placed 2 "(def a ...)")) "an elision dropped with the closing brackets after it")
  (is (= 1 (placed 2 "(def a ... 1)")) "cut at an ellipsis with code after it")
  (is (= 1 (placed 2 "(def a 1)\n(def x 9)")) "later lines ignored"))

(deftest ^{:stratum 2} a-finding-with-nothing-to-place-stays-test
  (is (= 2 (placed 2 nil)) "no quote")
  (is (= 2 (placed 2 "  ")) "a blank quote")
  (is (nil? (placed nil "(def a 1)")) "no line")
  (is (= 0 (placed 0 "(def a 1)")) "line 0")
  (is (= 12 (placed 12 "(def d 4)")) "a line past the last, beyond the window"))
