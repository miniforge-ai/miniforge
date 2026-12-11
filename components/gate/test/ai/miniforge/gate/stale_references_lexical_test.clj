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
(ns ai.miniforge.gate.stale-references-lexical-test
  "Prose masked to its length, and the end of each form in the masked
   text, as the reader bounds it."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.stale-references.lexical :as lexical]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} next-form
  "A form after each form under test, which its end must not reach."
  " :next")

(def ^{:stratum 0} whole-forms
  "Forms that begin a text, by what each shows."
  {"a token"                                 ":kept/key"
   "a string literal holding a paren"        "\"(\""
   "a paren character literal"               "\\("
   "a collection holding prose with parens"  "(f [\")\" \\] {:a 1}])"
   "a quoted list"                           "'(a b)"
   "a discarded form and the form after it"  "#_ a b"
   "metadata and the form it is on"          "^:private x"
   "a tagged literal"                        "#inst \"2026\""
   "a tagged literal whose tag holds #_"     "#my/config#_ {:a 1}"
   "a tag apart from its #, past #_ and ^"   "# #_ a ^:m my/c {:a 1}"
   "a reader conditional"                    "#?(:clj a)"
   "a set literal"                           "#{:a}"
   "a regex literal holding a paren"         "#\"(\""
   "a form after whitespace and commas"      " ,\n:kept/key"})

(defn ^{:stratum 0} end-of
  "Where `form-end` says the form that begins TEXT ends."
  [text]
  (lexical/form-end (lexical/masked-text text) 0))

(deftest ^{:stratum 0} form-head-kinds
  (testing "given each head → its kind, a token whole with any quote or #
            inside it, and none at a closing delimiter"
    (doseq [[text kind] {"#_ a" :discard "^:m a" :meta "'a" :quote "`a" :quote "~a" :unquote
                         "~@a" :unquote "@a" :unquote "#(f)" :dispatch "#{1}" :dispatch
                         "#?(:clj 1)" :dispatch "#'a" :tag "#inst \"x\"" :tag "(a)" :collection
                         "#^:m a" :meta "#, my/c" :tag-form "a'#b" :token "##Inf" :token ")" nil}]
      (is (= kind (second (lexical/form-head (lexical/masked-text text) 0))) text))
    (is (= [1 :token 5] (lexical/form-head " a'#b" 0))))
  (testing "given a number before a reader macro or `:`, or a tag holding `#`
            or apart from its `#` → the number ends there, as the readers
            end it, and the tag holds the `#` and runs past the whitespace"
    (doseq [[text end] {"1':k" 1 "0:k" 1 "-1#_ a" 2 "1.5e3%a" 5 "0x1F@x" 4 "2r101~x" 5 "#my/config#_ {}" 12
                        "#! c\n:k" 7}]
      (is (= end (nth (lexical/form-head text 0) 2)) text))))

(deftest ^{:stratum 0} masked-text-hides-prose-delimiters
  (testing "given a string, a character literal and a line comment holding
            parens → each is masked to its length, and the code's
            delimiters are kept"
    (is (= "(f \"x\" \"\"     \n)"
           (lexical/masked-text "(f \")\" \\( ;; )\n)"))))
  (testing "given `#!` after a line break, after a quote, and inside
            symbols → the first is a line comment; the walk reads the rest"
    (is (= "       \n'#! #_ b\n(f a#!b c'#! 1)" (lexical/masked-text "#! #_ a\n'#! #_ b\n(f a#!b c'#! 1)")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} form-end-is-past-each-whole-form
  (doseq [[shows form] whole-forms]
    (testing (str "given " shows " → its end, short of the next form")
      (is (= (count form) (end-of (str form next-form)))))))

(deftest ^{:stratum 1} form-end-where-no-form-begins
  (testing "given a closing delimiter after whitespace → the delimiter's
            index"
    (is (= (count "  ") (end-of (str "  )" next-form)))))
  (testing "given a collection no delimiter closes → the end of the text"
    (is (= (count "(a (b") (end-of "(a (b")))))
