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

(def ^{:stratum 0} ^:private elision
  "An ellipsis where the judge cut a quote short, with nothing but closing
   brackets after it on its line: a judge may elide a form's body and keep
   its closing brackets, as in `(catch Exception e ...))`. Code after an
   ellipsis is not part of it, so a quote holding such a line matches only
   where the file holds the ellipsis too."
  #"\s*(\.\.\.|…)[\s)\]}]*$")

(def ^{:stratum 0} ^:private ellipsis-onward
  "An ellipsis and the rest of its line, whatever follows it. When no line
   near a finding holds its quote's first line, placement matches that line
   up to here, so the finding moves to the code it starts with even when the
   judge kept code after the ellipsis."
  #"\s*(\.\.\.|…).*")

(defn- ^{:stratum 0} nearest
  "The first of HITS, line numbers nearest LINE first, unless the next is
   as near; nil when there are none."
  [line hits]
  (let [gaps (map #(abs (- % line)) hits)]
    (when (and (seq hits) (not= (first gaps) (second gaps)))
      (first hits))))

(defn- ^{:stratum 0} holds?
  "True when line number N of LINES contains TEXT."
  [lines text n]
  (str/includes? (get lines (dec n) "") text))

(defn- ^{:stratum 0} collapsed
  "TEXT with each run of whitespace made one space, and trimmed."
  [text]
  (str/trim (str/replace (str text) #"\s+" " ")))

(defn- ^{:stratum 0} occurrences
  "Each index at which TEXT holds PART, in order, overlapping ones
   included."
  [text part]
  (take-while some? (iterate #(some->> % inc (str/index-of text part)) (str/index-of text part))))

(defn- ^{:stratum 0} joined
  "The texts of NUMBERED, [line-number text] pairs, joined by single
   spaces."
  [numbered]
  (str/join " " (map second numbered)))

(defn- ^{:stratum 0} line-starts
  "A sorted map from the offset where each of NUMBERED, [line-number text]
   pairs, starts in their `joined` text to its line number."
  [numbered]
  (into (sorted-map)
        (map vector (reductions #(+ %1 (count (second %2)) 1) 0 numbered) (map first numbered))))

(defn- ^{:stratum 0} line-at
  "The line number whose text holds offset POS of the joined text that
   STARTS (from `line-starts`) describes: the line starting at the greatest
   offset not past POS."
  [starts pos]
  (some-> (first (rsubseq starts <= pos)) val))

(defn ^{:stratum 0} span-covers?
  "True when SPAN, [first last] line numbers as `quote-spans` gives them,
   covers a line number in LINE-SET."
  [line-set [from to]]
  (boolean (some line-set (range from (inc to)))))

(defn- ^{:stratum 0} quote-text
  "The text of QUOTE's first line with what CUT matches removed, trimmed;
   nil when there is none."
  [cut quote]
  (some-> quote str str/split-lines first (str/replace cut "") str/trim not-empty))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} near-hits
  "The line numbers of NEAR whose line of LINES holds TEXT, in NEAR's
   order; none when there is no TEXT."
  [lines near text]
  (when text (filter (partial holds? lines text) near)))

(defn ^{:stratum 1} elided?
  "True when judge FINDING's quote (:current) has an `elision`: code it
   left out, which may be anywhere in the form it quotes."
  [{:keys [current]}]
  (boolean (some (partial re-find elision) (str/split-lines (str current)))))

(defn ^{:stratum 1} gapped?
  "True when judge FINDING's quote (:current) has an `elision` before its
   last line: code left out between lines it quotes, which may be the
   change. `quote-spans` matches those lines as if nothing came between
   them, so it can miss the place the quote is about."
  [{:keys [current]}]
  (->> (str/split-lines (str current))
       (remove str/blank?)
       butlast
       (some (partial re-find elision))
       boolean))

(defn- ^{:stratum 1} cut-short?
  "True when QUOTE's first line has an ellipsis (`ellipsis-onward`): the
   judge may have left part of it out."
  [quote]
  (boolean (some->> quote str str/split-lines first (re-find ellipsis-onward))))

(defn- ^{:stratum 1} near-lines
  "The line numbers of LINES within `citation-drift` of LINE, nearest
   first; none when LINE is not a positive integer."
  [lines line]
  (when (pos-int? line)
    (filter #(<= 1 % (count lines)) (map (partial + line) citation-drift))))

(defn- ^{:stratum 1} quote-lines
  "QUOTE's lines, each without its `elision` and trimmed, less blank lines
   at either end; nil when none are left."
  [quote]
  (->> (str/split-lines (str quote))
       (map #(str/trim (str/replace % elision "")))
       (drop-while str/blank?) reverse (drop-while str/blank?) reverse vec not-empty))

(defn- ^{:stratum 1} line-runs
  "[first last] for each run of consecutive LINES that holds TEXT, a
   quote's lines as `quote-lines` reads them, line for line."
  [lines text]
  (let [n (count text)]
    (for [start (range 1 (+ (- (count lines) n) 2))
          :when (every? #(holds? lines (nth text %) (+ start %)) (range n))]
      [start (+ start n -1)])))

(defn- ^{:stratum 1} collapsed-lines
  "[line-number text] for each line of LINES that is not blank, its text
   collapsed (`collapsed`)."
  [lines]
  (->> (map vector (iterate inc 1) (map collapsed lines))
       (remove (comp empty? second))))

(defn- ^{:stratum 1} joined-spans
  "[first last] for each place the `joined` text of NUMBERED (from
   `collapsed-lines`) holds TEXT, a quote on one line as `quote-spans`
   collapses it: the lines the place starts and ends on."
  [numbered text]
  (let [starts      (line-starts numbered)
        last-offset (dec (count text))]
    (for [at (occurrences (joined numbered) text)]
      [(line-at starts at) (line-at starts (+ at last-offset))])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} placed-line
  "The line of LINES (a file's content split into lines) that judge FINDING
   is about: the nearest line within `citation-drift` of its cited :line
   that holds the first line of its quote (:current) without its `elision`,
   or, when no near line does, holds that line up to any ellipsis
   (`ellipsis-onward`). A match on a first line with an ellipsis
   (`cut-short?`), or on its prefix alone, is weaker evidence than the line
   the judge cited, so it does not move the finding off EDITED, the lines
   of the forms the change edits, onto a line outside them. Its cited :line
   when that line holds the quote, when no near line or two equally near
   lines do, or when it has no quote."
  [lines {:keys [line current]} edited]
  (let [near  (near-lines lines line)
        whole (near-hits lines near (quote-text elision current))
        moved (nearest line (if (seq whole)
                              whole
                              (near-hits lines near (quote-text ellipsis-onward current))))
        weak? (or (empty? whole) (cut-short? current))]
    (if (and moved (or (not weak?) (contains? edited moved) (not (contains? edited line))))
      moved
      line)))

(defn ^{:stratum 2} quote-spans
  "[first last] for each place in LINES (a file's content split into lines)
   that holds judge FINDING's quote (:current), in order: every place in the
   file the quote can be about. A place is a run of consecutive lines that
   holds the quote line for line (`line-runs`), or lines that hold it once
   whitespace is collapsed (`joined-spans`), since a judge may quote a form
   that spans lines on one line. The collapsed quote is its lines, each
   without its `elision`, joined: an elision that is not the quote's last
   would otherwise stay inside it. None when it has no quote or nothing
   holds it."
  [lines {:keys [current]}]
  (let [quoted (quote-lines current)]
    (->> (concat (some->> quoted (line-runs lines))
                 (some->> quoted (str/join " ") collapsed not-empty
                          (joined-spans (collapsed-lines lines))))
         distinct
         sort)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (placed-line ["(def a 1)" "" "(def b 2)"] {:line 2 :current "(def a 1)"} #{})
  :leave-this-here)
