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
(ns ai.miniforge.policy-pack.glob.char-class
  "Where a glob character class starts and ends, and whether its ranges
   are well formed.

   Two readers need the same answer. `glob/glob->regex` translates the
   class. The `.mdc` inline-array splitter must step over it whole, since a
   `{`, `}` or `,` inside a class is a literal, not a group or an item
   separator. With two copies of the rule, an array would split differently
   from how each item then matches. It lives here rather than in `glob`
   because a helper there would push that file to four layers.

   Layer 0: span, stray-hyphen?"
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} span
  "The character class whose `[` is at index `i` of `s`.

   An optional `!` after the `[` negates the class. A `]` as the first body
   character is a literal, so `[]a]` holds `]` and `a`. The class ends at the
   next `]`; every character before it is body, `{`, `}`, `,`, `\\` and `/`
   included.

   Returns:
   - `{:negated? bool :body-start b :end e}`: the body is `(subs s b e)` and
     `e` is the index of the closing `]`
   - nil when `s` has no `[` at `i`, or no `]` closes it. An unclosed `[` is
     a literal character."
  [^String s i]
  (when (and (< i (count s)) (= \[ (.charAt s i)))
    (let [n          (count s)
          negated?   (and (< (inc i) n) (= \! (.charAt s (inc i))))
          body-start (if negated? (+ i 2) (inc i))
          first-lit? (and (< body-start n) (= \] (.charAt s body-start)))
          end        (str/index-of s \] (if first-lit? (inc body-start) body-start))]
      (when end
        {:negated? negated? :body-start body-start :end end}))))

;; A `-` in a class body is read as `java.nio.file.PathMatcher` reads it:
;; first in the body it is a literal, and anywhere else it must follow a
;; character that is not already a range's end. A Java regex reads
;; `[a-b-c]` as `a` to `b`, `-` and `c`; PathMatcher refuses it, and the
;; author's meaning is unclear, so the pattern is refused here too.
;; The body is read by code point, as the regex reads it, so a character
;; outside the Basic Multilingual Plane is one character. PathMatcher reads
;; UTF-16 units: it takes the low surrogate after a range's end as a new
;; range start, so it accepts `[a-🧫-]`, which the regex reads as matching
;; `-`. That pattern is refused here, as `[a-b-]` is.
(defn ^{:stratum 0} stray-hyphen?
  "Whether the class `body`, negated or not, holds a `-` that starts no
   range: the second `-` in `[a-b-c]` or `[a-b-]`, or the second in `[--0]`.
   A `-` first in the body, as in `[-a]` or `[!-a]`, and one after a
   range's start and before the class's end, as in `[a-]`, are literals.
   As under PathMatcher, a `^` that opens a class that is not negated is a
   literal that starts no range, so `[^-a]` holds a stray `-` too. The
   body is read by code point, so `[🧪-🧫-]` holds a stray `-` as
   `[a-b-]` does."
  [negated? ^String body]
  (let [n     (count body)
        after (fn [i] (+ i (Character/charCount (.codePointAt body (int i)))))]
    (loop [i 0, range-start? false]
      (if (>= i n)
        false
        (let [c (.charAt body i)]
          (cond
            (not= \- c) (recur (after i) (not (and (zero? i) (not negated?) (= \^ c))))
            (zero? i) (recur (inc i) false)
            (not range-start?) true
            (>= (inc i) n) false
            :else (recur (after (inc i)) false)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (span "a[!x]b" 1)  ;; => {:negated? true :body-start 3 :end 4}
  (span "[]a]" 0)    ;; => {:negated? false :body-start 1 :end 3}
  (span "a[b" 1)     ;; => nil (unclosed: a literal `[`)
  (stray-hyphen? false "a-b-c") ;; => true
  (stray-hyphen? false "a-")    ;; => false

  :leave-this-here)
