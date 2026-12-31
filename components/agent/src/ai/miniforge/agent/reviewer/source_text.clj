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
(ns ai.miniforge.agent.reviewer.source-text
  "Reads Clojure source as text: the names its definition forms bind,
   whether it uses a name, and whether it holds a quoted line."
  (:require [clojure.string :as str])
  (:import (java.util.regex Matcher Pattern)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} definitions
  "Each `[head name]` that TEXT's definition forms bind, past any metadata:
   `(defn- ^:private f` gives `[\"defn-\" \"f\"]`."
  [text]
  (map (comp vec rest)
       (re-seq #"\(\s*(?:[\w.-]+/)?(def[\w-]*)\s+(?:\^(?:\{[^{}]*\}|:\S+)\s+)*([^\s()\[\]{}\"]+)"
               (str text))))

(def ^{:stratum 0} ^:private symbol-chars
  "Regex class body: the characters that can sit inside a symbol or
   keyword, so a name next to one is part of a longer name. Callers add
   `.`, `/` and `:` per side, since each means something different at a
   name's start than at its end."
  "\\w\\-?!*'<>=")

(defn ^{:stratum 0} squeeze
  "TEXT with each run of whitespace made one space, trimmed."
  [text]
  (str/trim (str/replace (str text) #"\s+" " ")))

(defn ^{:stratum 0} bare-name
  "TOKEN without its alias, `alias/f` naming `f`; a keyword keeps its
   namespace."
  [token]
  (let [token (str/trim token)]
    (if (str/starts-with? token ":") token (last (str/split token #"/")))))

(defn- ^{:stratum 0} line-parts [line]
  (->> (str/split (str line) #"\s*(?:\.\.\.|…)\s*")
       (map #(str/replace % #"[\s)]+$" ""))
       (remove str/blank?)))

(defn- ^{:stratum 0} part-pattern [part]
  (str/join "\\s+" (map #(Pattern/quote %) (str/split (str/trim part) #"\s+"))))

(defn ^{:stratum 0} line-starts
  "The index in TEXT where each of its lines starts, first line first."
  [text]
  (into [0] (keep-indexed #(when (= \newline %2) (inc %1))) (str text)))

(defn ^{:stratum 0} offsets
  "`[start end]` indexes into a text, given its `line-starts`, of a place a
   reader reports as 1-based `{:row :col :end-row :end-col}`, END exclusive."
  [starts {:keys [row col end-row end-col]}]
  [(+ (nth starts (dec row)) (dec col)) (+ (nth starts (dec end-row)) (dec end-col))])

(defn ^{:stratum 0} within?
  "True when `[start end]` lies inside one of SPANS."
  [spans [start end]]
  (boolean (some (fn [[from to]] (<= from start end to)) spans)))

(defn ^{:stratum 0} word-in?
  "True when TEXT holds WORD whole, not inside a longer identifier."
  [text word]
  (boolean (re-find (re-pattern (str "(?<!\\w)" (Pattern/quote word) "(?!\\w)")) (str text))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} uses?
  "True when TEXT holds TOKEN whole, not inside a longer symbol or keyword.
   An alias may come before it: `(alias/f x)` uses `f`."
  [text token]
  (let [pattern (str "(?<![" symbol-chars ".:])" (Pattern/quote token) "(?![" symbol-chars "/:])")]
    (boolean (re-find (re-pattern pattern) text))))

(defn- ^{:stratum 1} index-after [text from part]
  (let [edge    (str "(?:(?<![" symbol-chars ":])|(?![" symbol-chars ":]))")
        matcher (re-matcher (re-pattern (str edge (Pattern/quote part) edge)) text)]
    (when (.find matcher (int from)) (.end matcher))))

(defn ^{:stratum 1} spans
  "Each `[start end]` stretch of TEXT, END exclusive, that LINE matches:
   LINE's parts in order, any run of whitespace matching any other, a
   stretch LINE marks with `...` or `…` matching anything, and closing
   parens LINE leaves out free to follow. None when LINE keeps no part."
  [text line]
  (let [parts   (line-parts line)
        matcher ^Matcher (re-matcher (re-pattern (str/join "[\\s\\S]*?" (map part-pattern parts))) (str text))]
    (loop [found []]
      (if (and (seq parts) (.find matcher)) (recur (conj found [(.start matcher) (.end matcher)])) found))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} quoted-in?
  "True when TEXT holds LINE, both `squeeze`d. LINE may leave out closing
   parens, or a stretch it marks with `...` or `…`; the parts it keeps must
   appear in order, neither starting nor ending inside a symbol."
  [text line]
  (let [parts (line-parts line)]
    (boolean (and (seq parts) (reduce #(or (index-after text %1 %2) (reduced nil)) 0 parts)))))

;; Rich comment
(comment
  (definitions "(defn- ^{:stratum 0} f [x])")   ; => (["defn-" "f"])
  (uses? "(core/run! ctx)" "run!")              ; => true
  (quoted-in? "(f a b c)" "(f a ... c"))  ; => true
