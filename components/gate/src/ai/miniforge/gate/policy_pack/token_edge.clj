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
   that token, so `(try` is not a quote of `(try+` or of
   `(try-self-healing-on-failure e)`. An end the judge cut with an
   ellipsis may stop anywhere."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} token-char?
  "True when character C can continue a symbol or keyword: a letter, a
   digit, or punctuation a Clojure symbol holds inside it or at its end, as
   `+` in `try+`, `-` in `try-self-healing`, `?` in `valid?` and `#` in
   `x#`. The `.`, `:`, `,` and `;` that end prose are left out, so a quote
   of a docstring's words still matches before its full stop. False for
   nil, the character before a text's start or past its end."
  [c]
  (boolean (some->> c str (re-matches #"[\p{L}\p{N}*+!?'<>=/$%&|_#-]"))))

(defn- ^{:stratum 0} occurrences
  "Each index from offset FROM on at which TEXT holds PART, in order,
   overlapping ones included: for an empty PART, each index from FROM to
   TEXT's length."
  [text part from]
  (if (empty? part)
    (range from (inc (count text)))
    (take-while some? (iterate #(some->> % inc (str/index-of text part)) (str/index-of text part from)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runs-on?
  "True when PART, held in TEXT at index AT, has an end that EDGES names
   running on into a longer token: PART's character at that end and TEXT's
   character beyond it both continue a token (`token-char?`)."
  [text part edges at]
  (or (and (contains? edges :start) (token-char? (first part)) (token-char? (get text (dec at))))
      (and (contains? edges :end) (token-char? (last part)) (token-char? (get text (+ at (count part)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} whole-occurrences
  "Each index from offset FROM (0 unless given) at which TEXT holds PART
   (`occurrences`) whose ends that EDGES names do not run on into a longer
   token of TEXT (`runs-on?`). EDGES is a set of :start and :end, the ends
   of PART the judge wrote rather than cut with an ellipsis. With no EDGES,
   every index from FROM at which TEXT holds PART."
  ([text part edges] (whole-occurrences text part edges 0))
  ([text part edges from]
   (remove #(runs-on? text part edges %) (occurrences text part from))))
