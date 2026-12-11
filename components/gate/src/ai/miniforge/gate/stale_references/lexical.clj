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
   masked so that every delimiter left is code (`masked-text`), and where
   each form there ends (`form-end`)."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prose-pattern
  "The prose in Clojure source: a string literal (docstrings and regex
   literals included) and a line comment, which ends at a newline or a
   carriage return as the reader's does. An escape is a backslash and the
   character after it, a line terminator included (`(?s)`): a regex
   literal may escape a newline. A character literal is matched whole, as
   the reader reads it: the character after the backslash, then every
   character up to whitespace (`Character/isWhitespace` or a comma) or a
   terminating macro (`\\space`, `\\u0041`). So a quote or semicolon
   character opens neither, and no part of its name is left as a token.
   Possessive, so a long string literal cannot overflow the stack."
  #"(?s)\"[^\"\\]*+(?:\\.[^\"\\]*+)*+\"|;[^\r\n]*+|\\.[^\p{javaWhitespace},;\"@^`~()\[\]{}\\]*+")

(def ^{:stratum 0} space-pattern
  "The whitespace and commas the reader skips between forms."
  #"[\p{javaWhitespace},]*")

(def ^{:stratum 0} form-heads
  "How a form begins in `masked-text`, in the order tried, each with what
   follows that head within the form: the number of forms (2 after `#_`,
   which discards the first, and after `^`, whose first is metadata on
   the second; 1 after a quote, syntax quote, unquote, deref, var quote,
   read-eval, reader conditional, tagged literal's tag or the `#` of a
   fn, set or regex literal; 0 after a string literal or token, which is
   whole), or `:collection` after an opening delimiter."
  [[#"#_|\^" 2]
   [#"'|`|~@?|@|#\?@?|#'|#=|#(?=[({\"])|#[^\p{javaWhitespace},\";@^`~()\[\]{}\\#]+" 1]
   [#"[(\[{]" :collection]
   [#"\"[^\"]*+\"?|[^\p{javaWhitespace},\";@^`~()\[\]{}\\]++" 0]])

(defn ^{:stratum 0} prose-mask
  "What `masked-text` leaves of a `prose-pattern` match, as long as the
   match so the two texts' offsets agree: spaces for a comment; for a
   string literal its quotes around `x`s, and for a character literal
   `x`s, so each is still one form but hides its delimiters."
  [match]
  (let [n (count match)]
    (case (first match)
      \; (str/join (repeat n " "))
      \" (str "\"" (str/join (repeat (- n 2) "x")) "\"")
      (str/join (repeat n "x")))))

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

(defn ^{:stratum 1} form-end
  "The index in MASKED (`masked-text`) past the form that begins at index
   I, after any whitespace there: past a token or string literal, past a
   head and the forms `form-heads` gives it, or past a collection's
   elements and closing delimiter (the end of MASKED when none closes
   it). Where no form begins -- a closing delimiter, or the end -- the
   index of that."
  [masked i]
  (let [start       (+ i (count (match-at space-pattern masked i)))
        [head then] (some (fn [[pattern then]] (some-> (match-at pattern masked start) (vector then))) form-heads)
        after       (+ start (count head))]
    (case then
      nil         start
      :collection (min (inc (fixpoint #(form-end masked %) after)) (count masked))
      (nth (iterate #(form-end masked %) after) then))))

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
