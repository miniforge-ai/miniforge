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
(ns ai.miniforge.gate.stale-references-unevaluated-test
  "The forms a Clojure file never evaluates, top-level `(comment ...)`
   forms and `#_` discarded forms, are blanked whole: their bounds are
   the reader's, which no string, comment or character literal inside
   them moves."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.stale-references.unevaluated :as unevaluated]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} code-before
  "Code ahead of each form under test, which must be kept whole."
  "(def first-def :kept/before)\n")

(def ^{:stratum 0} code-after
  "Code after each form under test, which must be kept whole."
  "\n(def kept {:kept/after [1]})")

(def ^{:stratum 0} rich-comments
  "Top-level rich comments, which the reader reads as nil, by what each shows."
  {"a rich comment"                                 "(comment (f :gone/key))"
   "an empty rich comment"                          "(comment)"
   "a qualified rich comment"                       "(clojure.core/comment :gone/key)"
   "a rich comment with space before its head"      "( comment :gone/key)"
   "a rich comment whose string has an open paren"  "(comment (str \"(\" :gone/key))"
   "a rich comment with paren character literals"   "(comment [\\( \\) :gone/key])"
   "a rich comment whose line comment has a paren"  "(comment ;; )\n  :gone/key)"
   "a rich comment holding nested collections"      "(comment (def workflow {:workflow/id [:test #{1}]}))"
   "a rich comment holding a char outside the BMP"  "(comment \"\uD83D\uDE00\" :gone/key)"
   "a rich comment over \\r\\n line breaks"          "(comment\r\n  :gone/key\r\n)"
   "a rich comment headed past a discarded form"    "(#_ :ignored comment :gone/key)"
   "a rich comment with metadata on its head"       "(^:m comment :gone/key)"
   "a rich comment with `#^` metadata on its head"  "(#^:m comment :gone/key)"
   "a rich comment whose head a char literal ends"  "(comment\\a :gone/key)"})

(def ^{:stratum 0} discarded-forms
  "Forms the reader discards, by what each shows."
  {"a discarded keyword"                            "#_:gone/key"
   "a discarded form after whitespace"              "#_ (f :gone/key)"
   "two forms discarded by two #_"                  "#_ #_ :gone/key :gone/other"
   "a discarded form with metadata"                 "#_^:private (def gone :gone/key)"
   "a discarded namespaced map"                     "#_#:gone{:key 1}"
   "a discarded reader conditional"                 "#_#?(:clj :gone/key)"
   "a discarded tagged literal"                     "#_#inst \"2026\""
   "a discarded quoted form"                        "#_'(:gone/key)"
   "a discarded string with an open paren"          "#_\"(\""
   "a discarded regex literal with an open paren"   "#_#\"(\""
   "a discarded paren character literal"            "#_\\("
   "a discarded tag apart from its #"               "#_# #_ x ^:m my/config {:gone/key 0}"})

(def ^{:stratum 0} evaluated-forms
  "Text that names `comment` or `#_` but is code, a comment list nested
   in a form, which the forms around it may evaluate, or prose that
   `evaluated-text` leaves to `code-text`, by what each shows."
  {"a list headed by another symbol"   "(comment-out :kept/key)"
   "a quoted list headed by comment"   "'(comment :kept/key)"
   "an anonymous fn headed by comment" "#(clojure.core/comment :kept/key)"
   "a syntax-quoted list"              "`(clojure.core/comment :kept/key)"
   "a comment list in quoted data"     "'[(clojure.core/comment :kept/key)]"
   "a comment list after a spaced quote" "' (clojure.core/comment :kept/key)"
   "a comment list in a quote form"    "(quote (clojure.core/comment :kept/key))"
   "a comment list with metadata"      "^:m (clojure.core/comment :kept/key)"
   "a tag holding #_"                  "(def config #my/config#_ {:kept/key 0})"
   "a comment list in a fn"            "(defn f [] (clojure.core/comment (def b 2)) :kept/key)"
   "a comment list as a map value"     "(def opts {:example (clojure.core/comment :kept/key)})"
   "a comment list in a conditional"   "#?(:clj (clojure.core/comment :kept/key) :cljs 1)"
   "a call to a local named comment"   "(fn [comment] (comment :kept/key))"
   "a symbol that contains #_"         "(f x#_y)"
   "a string naming a rich comment"    "(f \"(comment :kept/key)\")"
   "a line comment naming #_"          ";; #_ :kept/key"
   "a reader comment naming #_"        "#! #_\n:kept/key"})

(defn ^{:stratum 0} blanked
  "TEXT as `evaluated-text` blanks an unevaluated form: a space for each
   UTF-16 char but a line break."
  [text]
  (str/escape text #(when-not (#{\return \newline} %) \space)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} evaluated-text-keeps-code
  (doseq [[shows text] evaluated-forms]
    (testing (str "given " shows " → it is unchanged")
      (let [content (str code-before text code-after)]
        (is (= content (unevaluated/evaluated-text content)))))))

(deftest ^{:stratum 1} evaluated-text-replaces-unevaluated-forms-whole
  (doseq [[shows form] (merge rich-comments discarded-forms)]
    (testing (str "given " shows " between code → it is blanked, line breaks
                   kept, and the code around it is unchanged")
      (is (= (str code-before (blanked form) code-after)
             (unevaluated/evaluated-text (str code-before form code-after)))))))

(deftest ^{:stratum 1} evaluated-text-bounds
  (testing "given a rich comment no delimiter closes → it runs to the end, as
            the reader reads it"
    (is (= (str code-before (blanked "(comment (f :gone/key)")) (unevaluated/evaluated-text (str code-before "(comment (f :gone/key)")))))
  (testing "given a discarded form at the end of a vector, or in quoted data
            → only the form is blanked, as the reader discards it there too"
    (is (= (str "[:kept/key " (blanked "#_:gone/key") "]") (unevaluated/evaluated-text "[:kept/key #_:gone/key]")))
    (is (= (str "'[:kept/key " (blanked "#_:gone/key") "]") (unevaluated/evaluated-text "'[:kept/key #_:gone/key]"))))
  (testing "given unevaluated forms at the start, at the end, side by side,
            right after a token, a symbol ending in a quote or a character
            literal → each is blanked and only the text between them is kept"
    (is (= (blanked "#_:gone/a (comment :gone/b)#_:gone/c") (unevaluated/evaluated-text "#_:gone/a (comment :gone/b)#_:gone/c")))
    (doseq [before [":kept/a" "value'" "\\a"]]
      (is (= (str before (blanked "(comment :gone/b)")) (unevaluated/evaluated-text (str before "(comment :gone/b)"))))))
  (testing "given `#_` before a number a reader macro or `:` ends → only the
            number is blanked"
    (is (= (str "[" (blanked "#_0") ":kept/a " (blanked "#_1") "':kept/b " (blanked "#_2#_ :gone/c") " :kept/d]")
           (unevaluated/evaluated-text "[#_0:kept/a #_1':kept/b #_2#_ :gone/c :kept/d]"))))
  (testing "given a run of discarded forms longer than the stack is deep, at
            top level or in a rich comment → it is blanked"
    (let [run (apply str (repeat 50000 "#_ :gone/key "))]
      (is (= (str (blanked run) ":kept/key") (unevaluated/evaluated-text (str run ":kept/key"))))
      (is (= (blanked (str "(comment " run ")")) (unevaluated/evaluated-text (str "(comment " run ")"))))))
  (testing "given `#!` after `#_` or a number, and inside a symbol → the
            comment is skipped and the symbol kept, as the reader reads them"
    (is (= (str "[" (blanked "#_#! #_\n:gone/a") "\n1#! #_\n{:kept/b 0}]")
           (unevaluated/evaluated-text "[#_#! #_\n:gone/a\n1#! #_\n{:kept/b 0}]")))
    (is (= (str "(def value'#! 1)\n" (blanked "(comment :gone/key)"))
           (unevaluated/evaluated-text "(def value'#! 1)\n(comment :gone/key)"))))
  (testing "given a local named comment → a nested call to it is kept, and a
            top-level rich comment is still blanked"
    (is (= (str "(fn [comment] (comment :kept/key))\n" (blanked "(comment :gone/key)"))
           (unevaluated/evaluated-text "(fn [comment] (comment :kept/key))\n(comment :gone/key)"))))
  (testing "given forms nested deeper than the stack can read → the text is
            unchanged, and no Error escapes"
    (let [deep (str (apply str (repeat 100000 "[")) "#_ :gone/key")]
      (is (= deep (unevaluated/evaluated-text deep)))))
  (testing "given any other Error → it escapes"
    (with-redefs [unevaluated/blank-spans (fn [& _] (throw (Error. "other")))]
      (is (thrown-with-msg? Error #"other" (unevaluated/evaluated-text "(comment)"))))))
