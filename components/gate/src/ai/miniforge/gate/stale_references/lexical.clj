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
(ns ai.miniforge.gate.stale-references.lexical
  "The forms in the text of a Clojure file: its prose (`prose-pattern`)
   masked so that every delimiter left is code (`masked-text`), how each
   form there begins (`form-head`), and where it ends (`form-end`)."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prose-pattern
  "The prose in Clojure source: a string literal (docstrings and regex
   literals included) and a line comment, `;`, or `#!` right after
   whitespace, a comma or a delimiter, where a form always begins (the
   walk skips the others, `space-pattern`), which ends at a newline or a
   carriage return as the reader's does. An escape is a backslash and the
   character after it, a line terminator included (`(?s)`): a regex
   literal may escape a newline. A character literal is matched whole, as
   the reader reads it: the character after the backslash, then every
   character up to whitespace (`Character/isWhitespace` or a comma) or a
   terminating macro (`\\space`, `\\u0041`). So a quote or semicolon
   character opens neither, and no part of its name is left as a token.
   Possessive, so a long string literal cannot overflow the stack."
  #"(?s)\"[^\"\\]*+(?:\\.[^\"\\]*+)*+\"|(?:;|(?<![^\p{javaWhitespace},\";@^`~()\[\]{}\\])#!)[^\r\n]*+|\\.[^\p{javaWhitespace},;\"@^`~()\[\]{}\\]*+")

(def ^{:stratum 0} space-pattern
  "The whitespace, commas and `#!` line comments the reader skips before
   a form."
  #"[\p{javaWhitespace},]*+(?:#![^\r\n]*+[\p{javaWhitespace},]*+)*+")

(def ^{:stratum 0} form-heads
  "How a form begins in `masked-text`, in the order tried, by kind:
   `#_` (:discard); `^` or `#^` (:meta); a quote or syntax quote (:quote); an
   unquote or deref (:unquote); the `#` of a fn or set literal, or a
   reader conditional (:dispatch); a var quote, read-eval, the `#` of a
   regex literal, or a tagged literal's tag, a `#` inside it included
   (:tag); a `#` apart from its tag (:tag-form); an opening delimiter
   (:collection); and a number, which ends at a reader macro or `:` as
   the readers end it, a string literal, or a token, which is whole, a
   quote or `#` inside it included (:token)."
  [[#"#_" :discard]
   [#"#?\^" :meta]
   [#"'|`" :quote]
   [#"~@?|@" :unquote]
   [#"#\?@?|#(?=[({])" :dispatch]
   [#"#'|#=|#(?=\")|#[^\p{javaWhitespace},\";@^`~()\[\]{}\\#][^\p{javaWhitespace},\";@^`~()\[\]{}\\]*+" :tag]
   [#"#(?=[\p{javaWhitespace},])" :tag-form]
   [#"[(\[{]" :collection]
   [#"[+-]?\d[^\p{javaWhitespace},\";@^`~()\[\]{}\\'#%:]*+|\"[^\"]*+\"?|[^\p{javaWhitespace},\";@^`~()\[\]{}\\]++" :token]])

(def ^{:stratum 0} forms-read
  "How many forms after its head a form of each kind (`form-heads`) but
   `#_` holds: 2 after `^`, whose first is metadata on the second, and
   after a `#` apart from its tag, whose first is the tag; 1 after a
   prefix; 0 after a token."
  {:meta 2 :tag-form 2 :quote 1 :unquote 1 :dispatch 1 :tag 1 :token 0})

(defn ^{:stratum 0} prose-mask
  "What `masked-text` leaves of a `prose-pattern` match, as long as the
   match so the two texts' offsets agree: spaces for a comment; for a
   string or character literal, quotes around `x`s, so each is still one
   form, hides its delimiters, and ends a token right before it as the
   reader's `\\` does."
  [match]
  (let [n (count match)]
    (if (#{\; \#} (first match))
      (str/join (repeat n " "))
      (str "\"" (str/join (repeat (- n 2) "x")) "\""))))

(defn ^{:stratum 0} match-at
  "The text PATTERN matches in S starting exactly at index I, or nil."
  [pattern ^String s i]
  (let [^java.util.regex.Matcher m (re-matcher pattern s)]
    (.region m (int i) (count s))
    (when (.lookingAt m) (.group m))))

(defn ^{:stratum 0} fixpoint
  "The first of X, (F X), (F (F X)) ... that F returns unchanged."
  [f x]
  (let [y (f x)]
    (if (= x y) x (recur f y))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} masked-text
  "CONTENT with each `prose-pattern` match masked (`prose-mask`), so
   every delimiter and reader macro left in it is code."
  [content]
  (str/replace content prose-pattern prose-mask))

(defn ^{:stratum 1} form-head
  "[start kind after] of the form MASKED (`masked-text`) holds at index
   I or after whitespace there: where it starts, the kind of its head
   (`form-heads`), and where that head ends. KIND is nil where no form
   begins: at a closing delimiter, or the end."
  [masked i]
  (let [start       (+ i (count (match-at space-pattern masked i)))
        [head kind] (some (fn [[pattern kind]] (some-> (match-at pattern masked start) (vector kind))) form-heads)]
    [start kind (+ start (count head))]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} form-end
  "The index in MASKED (`masked-text`) past the form at index I
   (`form-head`): past a token or string literal; past a head and the
   forms it holds (`forms-read`); past `#_`, the form it discards and the
   form after it, a run of `#_` in a loop so its length costs no stack;
   or past a collection's elements and closing delimiter (the end of
   MASKED when none closes it). Where no form begins -- a closing
   delimiter, or the end -- the index of that."
  [masked i]
  (let [[start kind after] (form-head masked i)]
    (case kind
      nil         start
      :collection (min (inc (fixpoint #(form-end masked %) after)) (count masked))
      :discard    (recur masked (form-end masked after))
      (nth (iterate #(form-end masked %) after) (forms-read kind)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A string literal masked: its paren is no delimiter
  (masked-text "(f \")\")")
  ;; => "(f \"x\")"

  ;; The end of a form, past the string literal whose paren it hides
  (form-end (masked-text "(f \")\") :next") 0)
  ;; => 7

  ;; `#_` with the form it discards, and the form after it
  (form-end (masked-text "#_ :a [:b] :next") 0)
  ;; => 10

  :leave-this-here)
