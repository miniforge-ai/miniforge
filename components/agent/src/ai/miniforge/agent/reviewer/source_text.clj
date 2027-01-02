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
  "Finds a quoted line in source text: the stretches of a file it matches,
   where a reader's place falls in the file, and whether a stretch holds a
   word whole."
  (:require [clojure.string :as str])
  (:import (java.util.regex Matcher Pattern)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private gap
  "What may part two words of a quote in the file: whitespace, commas and
   whole line comments, all of which Clojure reads as whitespace."
  "(?:[\\s,]|;[^\\n]*\\n)+")

(defn- ^{:stratum 0} line-parts [line]
  (->> (str/split (str line) #"\s*(?:\.\.\.|…)\s*")
       (map #(str/replace % #"[\s)]+$" ""))
       (remove str/blank?)))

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

(defn- ^{:stratum 0} end-after [from ^Matcher matcher]
  (when (and from (.find matcher (int from))) (.end matcher)))

(defn ^{:stratum 0} word-in?
  "True when TEXT holds WORD whole, not inside a longer identifier."
  [text word]
  (boolean (re-find (re-pattern (str "(?<!\\w)" (Pattern/quote word) "(?!\\w)")) (str text))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} part-pattern [part]
  (str/join gap (map #(Pattern/quote %) (str/split (str/trim part) #"\s+"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} spans
  "Each `[start end]` stretch of TEXT, END exclusive, that LINE matches:
   LINE's parts in order, any `gap` between its words matching any other, a
   stretch LINE marks with `...` or `…` matching anything, and closing
   parens LINE leaves out free to follow. None when LINE keeps no part.
   Each part is taken at its first place after the part before and never
   tried at a later one, so the search's time grows with the text alone,
   however many `...` LINE has."
  [text line]
  (let [[head & more] (map #(re-matcher (re-pattern (part-pattern %)) (str text)) (line-parts line))]
    (loop [from 0 found []]
      (let [start (when (and head (.find ^Matcher head (int from))) (.start ^Matcher head))
            end   (when start (reduce end-after (.end ^Matcher head) more))]
        (if end (recur end (conj found [start end])) found)))))

;; Rich comment
(comment
  (spans "(f a\n  b c)" "(f a ... c")             ; => [[0 10]]
  (within? (spans "(g x)" "(g x") [1 2])         ; => true
  (word-in? "check_all(ctx)" "check"))  ; => false
