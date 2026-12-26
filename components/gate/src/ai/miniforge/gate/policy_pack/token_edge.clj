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
(ns ai.miniforge.gate.policy-pack.token-edge
  "Where a text holds part of an LLM judge's quote whole: not stopping
   inside a longer token. A quote that ends where the judge ended it names
   that token, so `(try` is not a quote of `(try+`, of `(try.foo` or of
   `(try-self-healing-on-failure e)`. An end the judge cut with an
   ellipsis may stop anywhere."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private ^{:stratum 0} token
  "A token a quote's written end may not fall inside: a keyword's `:` or
   `::`, a number, a run of dots such as `..`, or a name. A number is a
   digit after an optional sign, then letters, digits and punctuation up
   to a `'`, `#` or `%`, where the reader ends it, or a `:`, which no
   number holds, so `1'foo` is `1` and then `'foo`. A name is an optional
   `.`, as in `.getName`, then the letters, digits and punctuation of a
   symbol or keyword name, as `+` in `try+`, `-` in `try-self-healing`,
   `?` in `valid?`, `'` in `x'` and `#` in `x#`. A combining mark, such as
   a U+0301 accent after an `e`, is part of a number or name as a letter is.
   A `.` is inside a number or name, and a `:` inside a name, only before
   more of it, as in `1.5`, `clojure.string` and `a:b`, so the full stop
   or colon that ends prose ends it. The colons are a token of their own,
   so `p/x` is whole in `:p/x`, but `:u/k` starts inside the `::` of
   `::u/k`. A `'` or `#` does not start a name: in `'foo` and `#'foo`
   they are the reader's. Each repetition is possessive, so a long run
   matches without the regex engine recursing once per character."
  #"::?|[+-]?\d(?:[\p{L}\p{M}\p{N}*+!?<>=/$&|_-]|\.(?=[\p{L}\p{M}\p{N}*+!?<>=/$&|_-]))*+|\.?[\p{L}\p{M}\p{N}*+!?<>=/$%&|_-](?:[\p{L}\p{M}\p{N}*+!?'<>=/$%&|_#-]|[.:](?=[\p{L}\p{M}\p{N}*+!?'<>=/$%&|_#-]))*+|\.+")

(defn- ^{:stratum 0} run-char?
  "True when character C can be part of a `token`: a letter, a combining
   mark, a digit, or punctuation a token holds, `.` and `:` included.
   False for nil, the character before a text's start or past its end."
  [c]
  (boolean (some->> c str (re-matches #"[\p{L}\p{M}\p{N}*+!?'<>=/$%&|_#.:-]"))))

(def ^:private ^{:stratum 0} joiners
  "The characters inside a name only before more of it, as `.` in
   `clojure.string` and `:` in `a:b`."
  #{\. \:})

(def ^:private ^{:stratum 0} reader-marks
  "The characters a name may go on with but not start with: before a name
   they are the reader's, as `'` in `'foo` and `#'` in `#'foo`."
  #{\' \#})

(def ^:private ^{:stratum 0} number-ends
  "The characters a name may go on with but a number ends at, as the
   reader ends it: `1'foo` is `1` and then `'foo`."
  #{\' \# \%})

(defn- ^{:stratum 0} occurrences
  "Each index from offset FROM on at which TEXT holds PART, in order,
   overlapping ones included: for an empty PART, each index from FROM to
   TEXT's length."
  [text part from]
  (if (empty? part)
    (range from (inc (count text)))
    (take-while some? (iterate #(some->> % inc (str/index-of text part)) (str/index-of text part from)))))

(defn- ^{:stratum 0} edge-offsets
  "The offsets of a text at which PART, held there at offset AT, has the
   ends EDGES names: AT for :start, just past PART for :end. None for an
   empty PART, which has no end."
  [part edges at]
  (when (seq part)
    (cond-> []
      (contains? edges :start) (conj at)
      (contains? edges :end)   (conj (+ at (count part))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} inside-token?
  "True when offset P of TEXT falls inside a `token`, after its start and
   before its end. A character that can start a name, a `run-char?`
   neither among the `joiners` nor the `reader-marks`, is always in a
   name or number, and that token goes on through a character neither
   among the `joiners` nor the `number-ends`, or through a `.` before
   one. So P is inside when such a character is just before P and its
   token goes on past P, or is just before a `.` at P's left that its
   token goes on through, as in `a.b` and `1.5`. Otherwise only the run
   of characters around P that a token can hold is read, since no token
   reaches past it."
  [text p]
  (let [name-char? #(and (run-char? %) (not (contains? joiners %)))
        starts?    #(and (name-char? %) (not (contains? reader-marks %)))
        goes-on?   #(and (name-char? %) (not (contains? number-ends %)))
        prev       (get text (dec p))
        c          (get text p)]
    (cond
      (not (and (run-char? prev) (run-char? c)))
      false

      (and (starts? prev)
           (or (goes-on? c) (and (= \. c) (goes-on? (get text (inc p))))))
      true

      (and (= \. prev) (goes-on? c) (starts? (get text (- p 2))))
      true

      :else
      (let [from    (loop [i p] (if (run-char? (get text (dec i))) (recur (dec i)) i))
            to      (loop [i p] (if (run-char? (get text i)) (recur (inc i)) i))
            at      (- p from)
            matcher (re-matcher token (subs text from to))]
        (loop []
          (cond
            (not (.find matcher))    false
            (<= at (.start matcher)) false
            (< at (.end matcher))    true
            :else                    (recur)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} whole-occurrences
  "Each index from offset FROM (0 unless given) at which TEXT holds PART
   (`occurrences`) with no end that EDGES names inside a token of TEXT
   (`edge-offsets`, `inside-token?`). EDGES is a set of :start and :end,
   the ends of PART the judge wrote rather than cut with an ellipsis. With
   no EDGES, every index from FROM at which TEXT holds PART."
  ([text part edges] (whole-occurrences text part edges 0))
  ([text part edges from]
   (remove #(some (partial inside-token? text) (edge-offsets part edges %))
           (occurrences text part from))))
