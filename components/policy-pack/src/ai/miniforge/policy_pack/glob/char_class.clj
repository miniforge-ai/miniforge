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
  "Where a glob character class starts and ends.

   Two readers need the same answer. `glob/glob->regex` translates the
   class. The `.mdc` inline-array splitter must step over it whole, since a
   `{`, `}` or `,` inside a class is a literal, not a group or an item
   separator. With two copies of the rule, an array would split differently
   from how each item then matches. It lives here rather than in `glob`
   because a helper there would push that file to four layers.

   Layer 0: span"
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

;------------------------------------------------------------------------------ Rich Comment
(comment
  (span "a[!x]b" 1)  ;; => {:negated? true :body-start 3 :end 4}
  (span "[]a]" 0)    ;; => {:negated? false :body-start 1 :end 3}
  (span "a[b" 1)     ;; => nil (unclosed: a literal `[`)

  :leave-this-here)
