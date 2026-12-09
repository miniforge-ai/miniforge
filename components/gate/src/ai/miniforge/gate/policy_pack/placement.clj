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
(ns ai.miniforge.gate.policy-pack.placement
  "The line an LLM-judge finding is about. The judge reads a file without
   line numbers and counts them itself, so the :line it cites can sit a line
   or two from the code it quotes under :current."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private citation-drift
  "Offsets from a judge's cited line to lines its quote may be on, nearest
   first. Where a dogfood judge's cited line missed its quote, the quote was
   one line away (most often the line before) or two; a quote further away
   may be another site's, so the cited line stands."
  [0 -1 1 -2 2])

(def ^{:stratum 0} ^:private trailing-elision
  "The ellipsis that ends a quote the judge cut short."
  #"(\.\.\.|…)\s*$")

(defn- ^{:stratum 0} holds?
  "True when line number N of LINES contains TEXT."
  [lines text n]
  (str/includes? (get lines (dec n) "") text))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} quote-text
  "The text of QUOTE's first line, trimmed and without a trailing
   elision; nil when there is none."
  [quote]
  (some-> quote str str/split-lines first (str/replace trailing-elision "") str/trim not-empty))

(defn- ^{:stratum 1} near-lines
  "The line numbers of LINES within `citation-drift` of LINE, nearest
   first; none when LINE is not a positive integer."
  [lines line]
  (when (pos-int? line)
    (filter #(<= 1 % (count lines)) (map (partial + line) citation-drift))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} placed-line
  "The line of LINES (a file's content split into lines) that judge FINDING
   is about: the nearest line within `citation-drift` of its cited :line
   that holds the first line of its quote (:current). Its cited :line when
   that line holds the quote, when no near line or two equally near lines
   do, or when it has no quote."
  [lines {:keys [line current]}]
  (let [text (quote-text current)
        hits (when text (filter (partial holds? lines text) (near-lines lines line)))
        gaps (map #(abs (- % line)) hits)]
    (if (and (seq hits) (not= (first gaps) (second gaps)))
      (first hits)
      line)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (placed-line ["(def a 1)" "" "(def b 2)"] {:line 2 :current "(def a 1)"})
  :leave-this-here)
