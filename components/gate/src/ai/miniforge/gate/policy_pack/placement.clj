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
   or two from the code it quotes under :current. A line holds a quote
   where it holds the quote's tokens whole (`token-edge`): `(try` is not
   held where the file has only `(try+`."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.gate.edited-forms :as edited-forms]
            [ai.miniforge.gate.policy-pack.token-edge :as token-edge]
            [clojure.set :as set]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private citation-drift
  "Offsets from a judge's cited line to lines its quote may be on, nearest
   first. Where a dogfood judge's cited line missed its quote, the quote was
   one line away (most often the line before) or two; a quote further away
   may be another site's, so the cited line stands."
  [0 -1 1 -2 2])

(def ^{:stratum 0} ^:private trailing-elision
  "The ellipsis that ends a quote line the judge cut short."
  #"(\.\.\.|…)\s*$")

(def ^{:stratum 0} ^:private leading-elision
  "The ellipsis that starts a quote whose beginning the judge left out."
  #"^\s*(\.\.\.|…)")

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

(def ^{:stratum 0} ^:private ellipsis
  "An ellipsis where the judge left part of a quote out, with the
   whitespace on either side of it."
  #"\s*(?:\.\.\.|…)\s*")

(def ^{:stratum 0} ^:private one-string
  "One string literal, alone or as the value of one keyword that holds no
   ellipsis, and nothing else. The string's repetition is possessive: a
   backtracking one overflows the stack on a string some thousands of
   characters long."
  #"\s*(?::(?!\S*(?:\.\.\.|…))[^\s\"\\,;()\[\]{}]+\s+)?\"(?:[^\"\\]|\\.)*+\"\s*")

(defn- ^{:stratum 0} holds?
  "True when line number N of LINES contains TEXT without either end of it
   that EDGES names running into a longer token
   (`token-edge/whole-occurrences`)."
  [lines text edges n]
  (boolean (seq (token-edge/whole-occurrences (get lines (dec n) "") text edges))))

(defn- ^{:stratum 0} collapsed
  "TEXT with each run of whitespace made one space, and trimmed."
  [text]
  (str/trim (str/replace (str text) #"\s+" " ")))

(defn- ^{:stratum 0} end-of-parts
  "The offset just past the last of PARTS where TEXT holds them in order
   from offset FROM, each after the one before; FROM when there are no
   PARTS, nil when TEXT does not hold them. Each of PARTS follows an
   ellipsis and each but the last precedes one, so only the last can have
   an end the judge wrote: held whole when LAST-EDGES names :end
   (`token-edge/whole-occurrences`)."
  [text from parts last-edges]
  (loop [pos from, [part & more :as left] parts]
    (if (empty? left)
      pos
      (when-let [at (first (token-edge/whole-occurrences text part (if more #{} last-edges) pos))]
        (recur (+ at (count part)) more)))))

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

(defn- ^{:stratum 0} top-level-forms
  "The spans of the top-level forms of LINES, the content of FILE, from
   `edited-forms/form-spans`, when FILE is read as forms
   (`edited-forms/form-file?`) and its content reads; nil otherwise."
  [file lines]
  (when (edited-forms/form-file? file)
    (let [spans (edited-forms/form-spans (str/join "\n" lines) false {})]
      (when-not (anomaly/anomaly? spans) spans))))

(defn- ^{:stratum 0} entry-units
  "The spans of the units of LINES, the content of FILE, when FILE is EDN
   data (`edited-forms/data-file?`) and its content reads: each map entry
   and vector element, and each map's or vector's head (see
   `edited-forms/form-spans`). Nil otherwise."
  [file lines]
  (when (edited-forms/data-file? file)
    (let [spans (edited-forms/form-spans (str/join "\n" lines) true)]
      (when-not (anomaly/anomaly? spans) spans))))

(defn- ^{:stratum 0} widened
  "SPAN, the [first last] lines of a quote matched with part of it left
   out, run on to the end of the top-level forms of FORMS (from
   `top-level-forms`) that hold its last line, the latest end when two
   forms share that line, or to LAST-LINE, the file's last, when FORMS is
   nil or none holds that line. The nearest place that holds the quote's
   end can close an inner form; where the forms are not known, the quote
   is not known to end sooner."
  [forms last-line [from to]]
  (let [ends (keep #(when (<= (:start %) to (:end %)) (:end %)) forms)]
    [from (if (seq ends) (apply max ends) last-line)]))

(defn- ^{:stratum 0} run-on
  "SPAN, the [first last] lines of a quote the judge cut short at its end,
   run on to the end of the top-level forms of FORMS (from
   `top-level-forms`) that hold its last line, the latest end when two
   forms share that line. When that line already ends them, or FORMS is
   nil or none holds it, to LAST-LINE, the file's last: the code left out
   then lies past the form, in code whose extent is not known."
  [forms last-line [from to]]
  (let [ends (keep #(when (<= (:start %) to (:end %)) (:end %)) forms)
        end  (when (seq ends) (apply max ends))]
    [from (if (and end (< to end)) end last-line)]))

(defn- ^{:stratum 0} run-back
  "SPAN, the [first last] lines of a quote whose beginning the judge left
   out, run back to the start of the top-level forms of FORMS (from
   `top-level-forms`) that hold its first line, the earliest start when two
   forms share that line. When that line already starts them, or FORMS is
   nil or none holds it, to line 1: the code left out then lies before the
   form, in code whose extent is not known."
  [forms [from to]]
  (let [starts (keep #(when (<= (:start %) from (:end %)) (:start %)) forms)
        start  (when (seq starts) (apply min starts))]
    [(if (and start (< start from)) start 1) to]))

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

(defn- ^{:stratum 0} written-ends
  "The ends of a quote the judge wrote, of :start and :end: both but one it
   cut, its start when FRONT-CUT and its end when END-CUT."
  [front-cut end-cut]
  (cond-> #{} (not front-cut) (conj :start) (not end-cut) (conj :end)))

(defn- ^{:stratum 0} without-blank-ends
  "ITEMS less those at either end whose text, as TEXT-OF reads it, is
   blank."
  [text-of items]
  (->> items (drop-while (comp str/blank? text-of)) reverse
       (drop-while (comp str/blank? text-of)) reverse))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} region-within
  "The lines of a quote's place, REGION, the [start end] offsets of the
   joined text it covers, when it lies inside one of ENTRIES (from
   `string-entries`): from the line it starts on, as STARTS (from
   `line-starts`) gives it, to the entry's last. Nil when none holds it."
  [starts entries [start end]]
  (when-let [entry (first (filter #(<= (:from %) start end (:to %)) entries))]
    [(line-at starts start) (:end entry)]))

(defn- ^{:stratum 1} near-hits
  "The line numbers of NEAR whose line of LINES holds TEXT with its EDGES
   whole (`holds?`), in NEAR's order; none when there is no TEXT."
  [lines near text edges]
  (when text (filter (partial holds? lines text edges) near)))

(defn- ^{:stratum 1} first-line-ends
  "The ends of QUOTE's first line the judge wrote, as `quote-text` reads it
   with CUT removed (`written-ends`): its end only when CUT does not match
   the line, so that what is left stops where the judge cut it."
  [cut quote]
  (written-ends false (some->> quote str str/split-lines first (re-find cut))))

(defn ^{:stratum 1} abridged?
  "True when judge FINDING's quote (:current) has an ellipsis anywhere
   (`ellipsis-onward`): code it may have left out, which may be the change.
   An ellipsis in the code itself counts too, since it cannot be told apart
   from the judge's."
  [{:keys [current]}]
  (boolean (re-find ellipsis-onward (str current))))

(defn- ^{:stratum 1} string-elided?
  "True when QUOTE has an ellipsis and reads as `one-string`: where the
   file holds it inside one such entry (`region-within`), what the judge
   left out is part of that entry's string. Any other quote may leave out
   code between entries, and the code it ends with may stand in more than
   one of them."
  [quote]
  (let [text (str quote)]
    (boolean (and (re-find ellipsis-onward text) (re-matches one-string text)))))

(defn- ^{:stratum 1} string-entries
  "{:from :to :end} for each of UNITS (from `entry-units`) whose source is
   `one-string`: the offsets it starts at and ends before in the `joined`
   text whose lines start at STARTS (from `line-starts`), and its last
   line. LINES is the file's content the units were read from. A column's
   offset is how long the line before it is once `collapsed`, so an entry
   after a space starts at that space, where no quote does."
  [lines starts units]
  (let [line-offset (set/map-invert starts)
        offset      (fn [line col]
                      (+ (line-offset line)
                         (count (collapsed (subs (get lines (dec line)) 0 (dec col))))))]
    (for [{:keys [text start end start-col end-col]} units
          :when (re-matches one-string text)]
      {:from (offset start start-col) :to (offset end end-col) :end end})))

(defn- ^{:stratum 1} gapped?
  "True when QUOTE has a `trailing-elision` on a line before its last that
   is not blank: the judge left code out between lines it quotes, and a place
   that holds those lines together need not be the place it is about."
  [quote]
  (->> (str/split-lines (str quote))
       (remove str/blank?)
       butlast
       (some (partial re-find trailing-elision))
       boolean))

(defn- ^{:stratum 1} cut-short?
  "True when QUOTE's last line that is not blank ends in a
   `trailing-elision`: the judge cut it short, so the code it is about may
   run on past what it holds."
  [quote]
  (boolean (some->> (str/split-lines (str quote)) (remove str/blank?) last
                    (re-find trailing-elision))))

(defn- ^{:stratum 1} cut-front?
  "True when QUOTE's first line that is not blank starts with a
   `leading-elision`: the judge left out the code before what it holds."
  [quote]
  (boolean (some->> (str/split-lines (str quote)) (remove str/blank?) first
                    (re-find leading-elision))))

(defn- ^{:stratum 1} near-lines
  "The line numbers of LINES within `citation-drift` of LINE, nearest
   first; none when LINE is not a positive integer."
  [lines line]
  (when (pos-int? line)
    (filter #(<= 1 % (count lines)) (map (partial + line) citation-drift))))

(defn- ^{:stratum 1} quote-lines
  "QUOTE's lines, each trimmed and without a `trailing-elision`, less blank
   lines at either end; nil when none are left."
  [quote]
  (->> (str/split-lines (str quote))
       (map #(str/trim (str/replace % trailing-elision "")))
       (without-blank-ends identity) vec not-empty))

(defn- ^{:stratum 1} quote-edges
  "For each of QUOTE's lines that `quote-lines` keeps, in order, the ends
   the judge wrote: :start unless it starts with a `leading-elision`, :end
   unless it ends with a `trailing-elision`."
  [quote]
  (->> (str/split-lines (str quote))
       (without-blank-ends #(str/replace % trailing-elision ""))
       (mapv #(written-ends (re-find leading-elision %) (re-find trailing-elision %)))
       not-empty))

(defn- ^{:stratum 1} quote-parts
  "QUOTE on one line, its whitespace collapsed (`collapsed`), as the parts
   the judge kept: split at each `ellipsis`, blank parts dropped. Nil when
   none are left. The code left out before the first part of a quote that
   starts with an ellipsis is taken in by `run-back`."
  [quote]
  (->> (str/split (collapsed quote) ellipsis) (remove str/blank?) vec not-empty))

(defn- ^{:stratum 1} line-runs
  "[first last] for each run of consecutive LINES that holds TEXT, a
   quote's lines as `quote-lines` reads them, line for line, each with the
   ends of it in EDGES (from `quote-edges`) whole (`holds?`)."
  [lines edges text]
  (let [n (count text)]
    (for [start (range 1 (+ (- (count lines) n) 2))
          :when (every? #(holds? lines (nth text %) (get edges % #{}) (+ start %)) (range n))]
      [start (+ start n -1)])))

(defn- ^{:stratum 1} collapsed-lines
  "[line-number text] for each line of LINES that is not blank, its text
   collapsed (`collapsed`)."
  [lines]
  (->> (map vector (iterate inc 1) (map collapsed lines))
       (remove (comp empty? second))))

(defn- ^{:stratum 1} regions
  "[start end], the offsets it starts at and ends before, for each place
   TEXT (from `joined`) holds PARTS, a quote on one line whole (as
   `quote-spans` collapses it) or split where the judge left text out
   (`quote-parts`): from each place holding the first part, the nearest
   places after it holding the rest in order (`end-of-parts`). EDGES names
   the quote's ends the judge wrote, :start, :end or both; each is held
   whole (`token-edge/whole-occurrences`)."
  [text edges [lead & more]]
  (for [at   (token-edge/whole-occurrences text lead (if more (disj edges :end) edges))
        :let [end (end-of-parts text (+ at (count lead)) more (disj edges :start))]
        :when end]
    [at end]))

(defn- ^{:stratum 1} region-lines
  "The [first last] lines a place, the [start end] offsets of REGION,
   starts and ends on, in the joined text whose lines start at STARTS
   (from `line-starts`)."
  [starts [start end]]
  [(line-at starts start) (line-at starts (dec end))])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} placed-line
  "The line of LINES (a file's content split into lines) that judge FINDING
   is about: the nearest line within `citation-drift` of its cited :line
   that holds the first line of its quote (:current) without its
   `trailing-elision`, or, when no near line does, holds that line up to any
   ellipsis (`ellipsis-onward`), as in `(catch Exception e ...))`. A line
   holds it only with the ends the judge wrote whole (`first-line-ends`), so
   `(try` does not move a finding to a line that has only `(try+`. Its
   cited :line when that line holds the quote, when no near line or two
   equally near lines do, or when it has no quote."
  [lines {:keys [line current]}]
  (let [near  (near-lines lines line)
        whole (near-hits lines near (quote-text trailing-elision current)
                         (first-line-ends trailing-elision current))]
    (or (nearest line (if (seq whole)
                        whole
                        (near-hits lines near (quote-text ellipsis-onward current)
                                   (first-line-ends ellipsis-onward current))))
        line)))

(defn ^{:stratum 2} quote-spans
  "[first last] for each place in LINES (a file's content split into lines)
   that holds judge FINDING's quote (:current), in order: every place in the
   file the quote can be about. A place is a run of consecutive lines that
   holds the quote line for line (`line-runs`), or lines that hold it once
   whitespace is collapsed (`regions`), since a judge may quote a form
   that spans lines on one line. The collapsed quote is its lines as
   `quote-lines` reads them, joined: a trailing elision on a line before the
   last would otherwise stay inside it. When nothing holds the quote that
   way, or it is `gapped?`, it is also read as having parts left out at
   each `ellipsis`, as a judge may cut a long form short: then each place
   holds its parts in order, across any lines between them, and runs on to
   the end of its top-level form in FILE (`widened`). In EDN data, where
   one top-level map can hold the whole file, a quote of one string cut
   short inside it (`string-elided?`) runs on only to the end of the entry
   that holds the whole place (`region-within`), when one does. Otherwise an
   ellipsis the file holds is the code's, not one the judge wrote. Each place of a
   quote `cut-short?` at its end runs on past what it holds (`run-on`), and
   of one `cut-front?` back before it (`run-back`), so the code the judge
   left out is inside the place. FILE is read as forms only when a place is
   run on or back. A place holds each end of the quote the judge wrote, and
   each line's in a run, whole (`token-edge`), so `(try` has no place
   where the file holds only `(try+`. With INSIDE-TOKENS? true, those ends
   may stop inside a longer token. None when it has no quote or nothing
   holds it."
  ([lines finding] (quote-spans lines finding {:inside-tokens? false}))
  ([lines {:keys [file current]} {:keys [inside-tokens?]}]
   (let [quoted     (quote-lines current)
         line-edges (when-not inside-tokens? (quote-edges current))
         edges      (if inside-tokens? #{} (written-ends (cut-front? current) (cut-short? current)))
         numbered   (collapsed-lines lines)
         text       (joined numbered)
         starts     (line-starts numbered)
         forms      (delay (top-level-forms file lines))
         entries    (delay (when (string-elided? current)
                             (string-entries lines starts (entry-units file lines))))
         spanned    (partial region-lines starts)
         widen      #(or (region-within starts @entries %) (widened @forms (count lines) (spanned %)))
         front      (if (cut-front? current) #(run-back @forms %) identity)
         end        (if (cut-short? current) #(run-on @forms (count lines) %) identity)
         held       (concat (some->> quoted (line-runs lines line-edges))
                            (some->> quoted (str/join " ") collapsed not-empty vector
                                     (regions text edges) (map spanned)))
         elided     (when (or (empty? held) (gapped? current))
                      (some->> (quote-parts current) (regions text edges)))]
     (->> (concat (map (comp front end) held)
                  (map (comp front (if (cut-short? current) (comp end spanned) widen)) elided))
          distinct
          sort))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (placed-line ["(def a 1)" "" "(def b 2)"] {:line 2 :current "(def a 1)"})
  :leave-this-here)
