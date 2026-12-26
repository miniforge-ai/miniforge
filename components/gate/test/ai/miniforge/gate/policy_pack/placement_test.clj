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
  (:require [ai.miniforge.gate.edited-forms :as edited-forms]
            [ai.miniforge.gate.policy-pack.placement :as placement]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private lines
  "A file with forms on lines 1, 3, 5, 7 and 8, where lines 5 and 7 hold
   the same `(def c 3)`."
  ["(def a 1)" "" "(def b 2)" "" "(def c 3)" "" "(def c 3)" "(def d 4)"])

(def ^{:stratum 0} ^:private form-lines
  "A file with `(defn f ...)` on lines 1-4, a comment in its first column
   on line 3, and `(defn g ...)` on line 6, where lines 2, 4 and 6 each
   hold `))`."
  ["(defn f [x]" "  (let [y (h (k x))]" ";; a note" "    (m y)))" "" "(defn g [] (m 1))"])

(def ^{:stratum 0} ^:private shared-lines
  "A file where `(defn before ...)` ends on line 2 and `(defn f ...)`
   starts on that line and runs to line 4, and line 2 also holds `))`."
  ["(defn before []" "  0) (defn f [x] (inc (dec x))" "  (prn :added)" "  x)"])

(def ^{:stratum 0} ^:private print-lines
  "A file whose line 2 prints a literal ellipsis and line 3 prints
   something else."
  ["(defn p []" "  (println \"...\")" "  (println \"added\"))"])

(def ^{:stratum 0} ^:private catalog-lines
  "An EDN catalog whose one top-level map holds the whole file: entries on
   line 2, line 3, lines 4-5 and line 6, the one on lines 4-5 a string that
   runs onto line 5 past an escaped quote."
  ["{:messages"
   " {:a/one \"First message, a long one\""
   "  :a/two \"Second\""
   "  :a/three \"Say \\\"hi\\\""
   "   to all\""
   "  :a/four \"Fourth\"}}"])

(def ^{:stratum 0} ^:private char-lines
  "EDN data whose first entry's value is the character literal for a
   double quote, with an entry added on line 3 between two alike ones."
  ["{:quote \\\""
   " :old \"done\""
   " :changed \"added\""
   " :new \"done\"}"])

(def ^{:stratum 0} ^:private comment-lines
  "EDN data whose first line ends in a `#!` comment holding a double
   quote, with an entry added on line 3 between two alike ones."
  ["{:a 1 #! say \"x"
   " :old \"done\""
   " :changed \"added\""
   " :new \"done\"}"])

(def ^{:stratum 0} ^:private nested-lines
  "EDN data whose first entry's value is a vector holding a vector, the
   inner one closing on line 2 and the outer on line 4."
  ["{:a [\"prefix\""
   " [\"near\"]"
   " \"unchanged\""
   " \"changed\"]"
   " :b \"base\"}"])

(def ^{:stratum 0} ^:private repeated-lines
  "EDN data holding `:b \"done\"` on lines 2 and 4, with an entry added on
   line 3 between them."
  ["{:a \"First part one\""
   " :p {:b \"done\"}"
   " :added 1"
   " :q {:b \"done\"}}"])

(def ^{:stratum 0} ^:private one-line-lines
  "EDN data whose first line holds an entry and a map with `:b \"done\"`,
   with an entry added on line 2 before the map on line 4 that holds it
   too."
  ["{:a \"First part one\" :p {:b \"done\"}"
   " :added 1"
   " :r 2"
   " :q {:b \"done\"}}"])

(def ^{:stratum 0} ^:private touching-lines
  "EDN data whose first line holds two entries with no space between them,
   with an entry added on line 2."
  ["{:a \"one\":p \"done\""
   " :added 1"
   " :q \"done\"}"])

(def ^{:stratum 0} ^:private shared-line-lines
  "EDN data whose entry on lines 1-2 ends on the line the next one starts
   on, with an entry added on line 3."
  ["{:a   \"First"
   "   part\"   :p {:b \"done\"}"
   " :added 1"
   " :q {:b \"done\"}}"])

(def ^{:stratum 0} ^:private alike-lines
  "EDN data whose first and last entries hold the same string, with an
   entry added on line 2 between them."
  ["{:p/x \"done\""
   " :added 1"
   " :q \"done\"}"])

(def ^{:stratum 0} ^:private set-lines
  "EDN data whose first entry's value is a set of two strings."
  ["{:s #{\"one two\" \"three four\"}"
   " :added 1}"])

(def ^{:stratum 0} ^:private keyword-text-lines
  "EDN data whose first line holds a string that ends in `:k ` and another
   string, with an entry added on line 2."
  ["{:a \"see :k \" :p \"x\""
   " :added 1"
   " :q \"y\"}"])

(def ^{:stratum 0} ^:private long-lines
  "EDN data whose first entry holds an 8,000-character string."
  [(str "{:a/long \"" (apply str (repeat 8000 "x")) "\"") " :a/two \"Second\"}"])

(def ^{:stratum 0} ^:private long-quote
  "A quote of the first entry of `long-lines`, cut short inside its
   string."
  (str ":a/long \"" (apply str (repeat 8000 "x")) "...\""))

(def ^{:stratum 0} ^:private data-file
  "A path read as EDN data, so that its entries are known."
  "messages.edn")

(def ^{:stratum 0} ^:private source-file
  "A path read as Clojure source, so that a quote's top-level form is
   known."
  "demo.clj")

(def ^{:stratum 0} ^:private prose-file
  "A path not read as forms, so that a quote's top-level form is not
   known."
  "notes.md")

(deftest ^{:stratum 0} span-covers-a-line-of-the-set-test
  (is (true? (placement/span-covers? #{4 9} [3 5])))
  (is (true? (placement/span-covers? #{5} [5 5])) "a one-line span")
  (is (false? (placement/span-covers? #{2 6} [3 5])) "lines on either side")
  (is (false? (placement/span-covers? #{nil} [3 5])) "no line"))

(deftest ^{:stratum 0} a-quote-with-an-ellipsis-is-abridged-test
  (is (true? (placement/abridged? {:current "(defn a\n  []\n  ...)"})))
  (is (true? (placement/abridged? {:current "(def a …"})))
  (is (true? (placement/abridged? {:current "(def c ... (def d 4)"})) "code after the ellipsis")
  (is (true? (placement/abridged? {:current "(str \"a...\" x)"})) "an ellipsis in the code")
  (is (false? (placement/abridged? {:current "(def a 1)"})))
  (is (false? (placement/abridged? {})) "no quote"))

(deftest ^{:stratum 0} a-quote's-whole-first-line-is-matched-before-its-prefix-test
  (let [file ["(def s (str \"a...\" x))" "(def t (str \"a\" y))"]]
    (is (= 1 (placement/placed-line file {:line 2 :current "(str \"a...\" x)"}))
        "the file holds a literal ellipsis on the line before the cited one")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} placed
  "The line `placement/placed-line` places a finding at LINE quoting
   CURRENT on in `lines`."
  [line current]
  (placement/placed-line lines {:line line :current current}))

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
  (testing "an ellipsis followed only by closing brackets matches the parts around it"
    (is (= [[7 8]] (placement/quote-spans lines {:current "(def c 3)\n(def d ...)"})))
    (is (= [[7 8]] (placement/quote-spans lines {:current "(def c 3) (def d …)"}))))
  (testing "a trailing elision on a line before the last, held line for line, on one line, and as parts"
    (is (= [[1 2] [1 5] [4 4] [4 5]]
           (placement/quote-spans ["(try (f)" "(catch Exception e" "  nil))" "(try (f) (catch Exception e" "  2))"]
                                  {:current "(try (f) ...\n(catch Exception e"}))))
  (testing "part of the quote left out, as a judge may cut a long form short"
    (is (= [[3 5]] (placement/quote-spans lines {:file source-file :current "(def b ... (def c 3)"})))
    (is (= [[5 8] [7 8]] (placement/quote-spans lines {:file source-file :current "(def c … 4)"}))
        "from each place that holds the part before the elision")
    (is (= [[1 5]] (placement/quote-spans lines {:file source-file :current "(def a 1) … (def b 2) ... 3)"}))
        "two elisions")
    (is (= [[1 4]] (placement/quote-spans form-lines {:file source-file :current "(defn f [x] ... ))"}))
        "on to the end of the top-level form, past a comment in its first column, and no further")
    (is (= [[1 6]] (placement/quote-spans form-lines {:file prose-file :current "(defn f [x] ... ))"}))
        "on to the end of a file not read as forms")
    (is (= [[2 4]] (placement/quote-spans shared-lines {:file source-file :current "(defn f [x] ... ))"}))
        "on to the latest end of the forms that share the line")
    (is (= [[1 4]] (placement/quote-spans form-lines {:file source-file :current "(defn f [x]\n  (let [y (h (k x))] ..."}))
        "held as written but cut short at its end: on to the end of the top-level form")
    (is (= [[1 4]] (placement/quote-spans form-lines {:file source-file :current "...\n    (m y)))"}))
        "its start left out on a line of its own: back to the start of the top-level form")
    (is (= [[1 4] [1 6]] (placement/quote-spans form-lines {:file prose-file :current "...\n    (m y)))"}))
        "in a file not read as forms: back to its first line, and, read as parts, on to its last")
    (is (= [[1 6]] (placement/quote-spans form-lines {:file source-file :current "...\n(defn g [] (m 1))"}))
        "its start left out before the form's first line: back to the file's first line")
    (is (= [[1 6]] (placement/quote-spans form-lines {:file source-file
                                                      :current "(defn f [x]\n  (let [y (h (k x))]\n;; a note\n    (m y)))\n..."}))
        "cut short after the form's last line: on to the file's last line")
    (is (= [[1 6]] (placement/quote-spans form-lines {:file source-file :current "(defn f [x] ... (m y))) ..."}))
        "read as parts and cut short after the form's last line: on to the file's last line"))
  (testing "an elision before the last line: also the parts in order, across lines between them"
    (let [file ["(defn x []" "  (try (f)" "    (catch Exception e" "      nil)))" ""
                "(defn y []" "  (try (f)" "    (g)" "    (catch Exception e" "      nil)))"]]
      (is (= [[2 3] [2 4] [7 10]]
             (placement/quote-spans file {:file source-file :current "(try (f) ...\n(catch Exception e"})))))
  (testing "in EDN data, an ellipsis inside a string: on to the end of the entry holding the quote's end"
    (is (= [[2 2]] (placement/quote-spans catalog-lines {:file data-file :current ":a/one \"First message, a ...\""})))
    (is (= [[4 5]] (placement/quote-spans catalog-lines {:file data-file :current ":a/three \"Say ...\""}))
        "the quote's end matched at an escaped quote: the entry holds the rest of the string")
    (is (= [[2 6]] (placement/quote-spans catalog-lines {:file data-file :current ":a/one ... :a/two"}))
        "an ellipsis outside the strings: on to the end of the top-level form")
    (is (= [[2 6]] (placement/quote-spans catalog-lines {:file data-file :current ":a/one \"First ...\" ... :a/two"}))
        "one ellipsis inside a string and one outside: on to the end of the top-level form")
    (is (= [[2 6]] (placement/quote-spans catalog-lines {:file source-file :current ":a/one \"First message, a ...\""}))
        "in Clojure source: on to the end of the top-level form")
    (is (= [[1 4]] (placement/quote-spans char-lines {:file data-file :current ":quote \\\" ... \"done\""}))
        "a character literal for a double quote opens no string, so the ellipsis is outside one")
    (is (= [[1 4]] (placement/quote-spans char-lines {:file data-file :current ":quote \\... \"done\""}))
        "a backslash before an ellipsis leaves the ellipsis outside the strings")
    (is (= [[1 4]] (placement/quote-spans char-lines {:file data-file :current ":quote \\… \"done\""}))
        "the same, with an ellipsis character")
    (is (= [[1 4]] (placement/quote-spans comment-lines {:file data-file :current "#! say \"x ... \"done\""}))
        "a double quote in a `#!` comment opens no string, so the ellipsis is outside one")
    (is (= [[1 1]] (placement/quote-spans long-lines {:file data-file :current long-quote}))
        "a string thousands of characters long is read whole")
    (is (= [[1 4]] (placement/quote-spans repeated-lines {:file data-file :current ":a \"First ... :b \"done\""}))
        "a string left open runs into the next one's opening quote: the code it ends with may be the later copy")
    (is (= [[1 4]] (placement/quote-spans repeated-lines {:file data-file :current "one\" ... \"done"}))
        "a quote from inside one string to inside another leaves out the code between them; the `one` in line 2's `done` is not the word it quotes")
    (is (= [[1 3]] (placement/quote-spans keyword-text-lines {:file data-file :current ":k \" ... \""}))
        "the same, where the first string ends in what reads as a keyword")
    (is (= [[1 4]] (placement/quote-spans repeated-lines {:file data-file :current ":a \"First ... done\""}))
        "quoted as one string, but matched from one entry into another")
    (is (= [[1 4]] (placement/quote-spans one-line-lines {:file data-file :current ":a \"First ... :b \"done\""}))
        "a string left open, matched inside one line that holds both entries")
    (is (= [[1 4]] (placement/quote-spans one-line-lines {:file data-file :current ":a \"First ... done\""}))
        "quoted as one string, but matched across two entries on one line")
    (is (= [[1 1]] (placement/quote-spans one-line-lines {:file data-file :current ":a \"First ... one\""}))
        "held by one of the entries that share a line")
    (is (= [[1 4]] (placement/quote-spans shared-line-lines {:file data-file :current ":a \"First ... done\""}))
        "matched across two entries that share the line one ends on")
    (is (= [[1 2]] (placement/quote-spans shared-line-lines {:file data-file :current ":a \"First ... part\""}))
        "held by an entry that ends on a line another starts on")
    (is (= [[1 3]] (placement/quote-spans touching-lines {:file data-file :current "\":p ... \""}))
        "a quote from one string's closing quote to the next one's opening quote")
    (is (= [[1 1]] (placement/quote-spans touching-lines {:file data-file :current ":p \"do...\""}))
        "held by an entry that starts right after another's string")
    (is (= [[1 4]] (placement/quote-spans one-line-lines {:file data-file :current ":p... \"done\""}))
        "the ellipsis follows the keyword, so it is outside the string")
    (doseq [quote [":p... \"done\"" ":p ... \"done\"" "p/x ... done"]]
      (is (= [[1 3]] (placement/quote-spans alike-lines {:file data-file :current quote}))
          (str "not quoted as one string, so it may end at the later copy: " quote)))
    (is (= [[1 2]] (placement/quote-spans set-lines {:file data-file :current "\"one ... four\""}))
        "quoted as one string, but matched across two strings of one entry")
    (is (= [[1 1]] (placement/quote-spans repeated-lines {:file data-file :current "\"First ... one\""}))
        "one string with no keyword, cut short in its middle")
    (is (= [[1 5]] (placement/quote-spans nested-lines {:file data-file :current ":a [\"prefix...\"]"}))
        "a bracket outside the strings may close a collection cut short: on to the end of the top-level form"))
  (testing "the file is read as forms only when a place is widened"
    (let [reads (atom 0)]
      (with-redefs [edited-forms/form-spans (fn [& _] (swap! reads inc) [])]
        (placement/quote-spans lines {:file source-file :current "(def c 3)"})
        (placement/quote-spans lines {:file source-file :current "(def x 9)"}))
      (is (zero? @reads))))
  (testing "an ellipsis the file holds is the code's, not the judge's"
    (is (= [[2 2]] (placement/quote-spans print-lines {:file source-file :current "(println \"...\")"}))))
  (testing "nothing held, or nothing quoted"
    (is (empty? (placement/quote-spans lines {:current "(def c 3)\n(def a 1)"})))
    (is (empty? (placement/quote-spans lines {:current "(def x 9)"})))
    (is (empty? (placement/quote-spans lines {})))
    (is (empty? (placement/quote-spans lines {:current "(def d 4) (def a 1)"})))
    (is (empty? (placement/quote-spans lines {:current "(def d 4) ... (def a 1)"}))
        "the parts held, but not in order")
    (is (= [[1 5] [1 7]] (placement/quote-spans lines {:file source-file :current "... (def c 3)"}))
        "the start left out before a form's first line: back to the file's first line")
    (is (empty? (placement/quote-spans lines {:current "\n"})))
    (is (empty? (placement/quote-spans lines {:current "…"})))))

(deftest ^{:stratum 1} a-quote-is-held-only-with-the-tokens-it-ends-on-whole-test
  (let [file ["(defn a []" "  (try+ (f)" "    (catch Object _ nil)))"
              "(defn b [] (try (g) (catch Exception _ nil)))"
              "(defn c [e] (try-self-healing-on-failure e))"]]
    (testing "an end the judge wrote does not stop inside a longer token"
      (is (= [[4 4]] (placement/quote-spans file {:file source-file :current "(try"}))
          "`(try` is not held in `(try+` or in `(try-self-healing-on-failure`")
      (is (= 4 (placement/placed-line file {:line 2 :current "(try"}))
          "a finding cited at `(try+` and quoting `(try` moves to the plain `(try`")
      (is (empty? (placement/quote-spans file {:file source-file :current "y+ (f)"}))
          "nor does a start the judge wrote")
      (is (empty? (placement/quote-spans file {:file source-file :current "(defn a []\n  (try"}))
          "each line of a quote held across lines")
      (is (= [[1 2]] (placement/quote-spans file {:file source-file :current "(defn a []\n  (try+"}))))
    (testing "an end the judge cut with an ellipsis may stop inside a token"
      (is (= [2 4 5] (map first (placement/quote-spans file {:file source-file :current "(try ..."}))))
      (is (= [1] (map first (placement/quote-spans file {:file source-file :current "... y+ (f)"})))
          "run back to the start of its form"))
    (testing "given :inside-tokens? → any end may stop inside a token, and nothing is run on or back"
      (doseq [[spans quote] [[[[2 2] [4 4] [5 5]] "(try"]
                             [[[2 2]] "y+ (f)"]
                             [[[1 2]] "(defn a []\n  (try"]
                             [[[1 2]] "(defn a\n  (tr"]
                             [[[1 2]] "(defn a [] (try"]
                             [[] "(tryst"]]]
        (is (= spans (placement/quote-spans file {:file source-file :current quote} {:inside-tokens? true})) quote)))
    (testing "punctuation after a quoted word ends the word"
      (is (= [[2 2]] (placement/quote-spans ["(defn f" "  \"Uses the default.\"" "  [] 1)"]
                                            {:file source-file :current "Uses the default"}))))
    (testing "the reader's quote and var-quote are not part of the symbol after them"
      (is (= [[1 1] [2 2]] (placement/quote-spans ["(defn f [] 'foo)" "(defn g [] #'foo)"]
                                                  {:file source-file :current "foo)"})))
      (is (= 1 (placement/placed-line ["(defn f [] 'foo)" "(def x 1)"] {:line 2 :current "foo)"})))
      (is (= [[1 1]] (placement/quote-spans ["(defn f [] [1'foo])" "(defn g [] [x'foo])"]
                                            {:file source-file :current "foo])"}))))
    (testing "a `.` inside a name is part of it, and so are a run of dots and the second colon of `::`"
      (is (= [[2 2]] (placement/quote-spans ["(try.foo x)" "(try y)"] {:file source-file :current "(try"})))
      (is (= [[2 2]] (placement/quote-spans ["(.. x y)" "(. x y)"] {:file source-file :current "(."})))
      (is (= [[2 2]] (placement/quote-spans ["{::u/k 1}" "{:u/k 2}"] {:file source-file :current ":u/k"}))))))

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
