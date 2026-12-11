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
(ns ai.miniforge.gate.stale-references.unevaluated
  "The forms a Clojure file never evaluates, `(comment ...)` forms and
   `#_` discarded forms, and the file with them blanked
   (`evaluated-text`)."
  (:require [ai.miniforge.gate.stale-references.lexical :as lexical]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unevaluated-start
  "Where a form the reader never evaluates begins in
   `lexical/masked-text`: `#_` after a reader boundary (the start,
   whitespace, a comma, a delimiter or a quote, so not inside a symbol
   such as `x#_y` nor after a prefix such as `'`), whose match ends where
   the form it discards begins; or, matched empty, the opening
   parenthesis of a list headed by `comment` or `clojure.core/comment`
   that no prefix (`#`, `'`, a syntax quote, `~`, `@`, `^`) turns into
   another form."
  #"(?<![^\p{javaWhitespace},\"()\[\]{}])#_|(?<![#'`~@^])(?=\([\p{javaWhitespace},]*(?:clojure\.core/)?comment(?![^\p{javaWhitespace},\";@^`~()\[\]{}\\]))")

(defn ^{:stratum 0} blank
  "S with every UTF-16 char but a line break a space, so every offset in
   it, which `subs` counts in UTF-16 chars, still holds."
  [s]
  (str/escape s #(when-not (#{\return \newline} %) \space)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} blank-spans
  "TEXT with each [start end] of SPANS (in order, none overlapping)
   blanked (`blank`) and the text between them unchanged, in one pass."
  [text spans]
  (let [cuts (partition 2 1 (concat [0] (apply concat spans) [(count text)]))]
    (apply str (map (fn [f [from to]] (f (subs text from to)))
                    (cycle [identity blank])
                    cuts))))

(defn ^{:stratum 1} unevaluated-spans
  "The [start end] of each outermost form MASKED (`lexical/masked-text`)
   never evaluates, in order: a `(comment ...)` form, and `#_` with the
   form it discards (`unevaluated-start`), each to its
   `lexical/form-end`."
  [masked]
  (let [^java.util.regex.Matcher m (re-matcher unevaluated-start masked)]
    (loop [from 0, spans []]
      (if (.find m (int from))
        (let [end (lexical/form-end masked (.end m))]
          (recur end (conj spans [(.start m) end])))
        spans))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} evaluated-text
  "CONTENT with each form it never evaluates (`unevaluated-spans`)
   blanked (`blank-spans`), found and bounded in its `lexical/masked-text`
   so that no string, comment or character literal moves a bound. The
   rest of CONTENT is unchanged."
  [content]
  (let [text (str content)]
    (blank-spans text (unevaluated-spans (lexical/masked-text text)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A rich comment and a discarded form are blanked; the code after stays
  (evaluated-text "(def a :kept/key)\n(comment (f \"(\" \\)))\n#_ :gone/key (def b 1)")
  ;; => "(def a :kept/key)\n                    \n             (def b 1)"

  ;; Each span, outermost only
  (unevaluated-spans (lexical/masked-text "#_ #_ :a :b (comment #_ :c)"))
  ;; => [[0 11] [12 27]]

  :leave-this-here)
