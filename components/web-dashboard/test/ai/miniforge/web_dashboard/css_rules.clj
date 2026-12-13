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
(ns ai.miniforge.web-dashboard.css-rules
  "Reads text color and background declarations out of a stylesheet for the
   contrast test. Rules are taken in source order, and a later rule for the
   same selector overrides an earlier one, as the cascade does for rules of
   equal specificity."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} rule-blocks
  "[selector-list body] for each innermost `selector { body }` in css, with
   comments removed and the selector's whitespace collapsed. A rule inside
   `@media` comes out like any other rule."
  [css]
  (for [[_ selector body] (re-seq #"([^{}]+)\{([^{}]*)\}" (str/replace css #"(?s)/\*.*?\*/" ""))]
    [(str/join " " (str/split (str/trim selector) #"\s+")) body]))

(def ^{:stratum 0} state-suffix
  "Trailing user-action pseudo-classes. `.btn:hover` styles the same element
   as `.btn`, so it keeps whatever `.btn` declares and it does not."
  #"(?::(?:hover|focus|focus-visible|focus-within|active|visited|checked|disabled))+$")

(defn ^{:stratum 0} selectors
  "The selectors of a selector list, split on commas outside parentheses."
  [selector-list]
  (map str/trim (str/split selector-list #",(?![^(]*\))")))

(defn ^{:stratum 0} declaration
  "The value of the last declaration of prop in a rule body, which is the
   one the cascade applies, or nil, also for a nil body. prop is a regex
   fragment, so one call can match several property names. A value ends at
   `;` or at the end of the body, so a final declaration without `;` counts."
  [body prop]
  (some->> body
           (re-seq (re-pattern (str "(?<![-\\w])" prop ":\\s*([^;]+)")))
           last
           second
           str/trim))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fill-declarations
  "The `:color` and `:background` a rule body declares, leaving out any it
   does not declare. The background is whichever of `background` and
   `background-color` the body declares last."
  [body]
  (into {}
        (remove (comp nil? val))
        {:color      (declaration body "color")
         :background (declaration body "background(?:-color)?")}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fill-states
  "[selector {:color :background}] for each rule that declares a text color
   or a background, merged over what earlier rules for the same selector
   declared. Each state an override produces is listed, so a later rule or a
   media query that changes one half of a pair is checked with the other.
   A `:hover` or other `state-suffix` rule starts from its base selector's
   state, so hover text is checked on a hover fill and the reverse."
  [css]
  (let [step (fn [[states seen] [selector decls]]
               (let [base  (str/replace selector state-suffix "")
                     state (merge (get seen base) (get seen selector) decls)]
                 [(conj states [selector state]) (assoc seen selector state)]))]
    (first
     (reduce step
             [[] {}]
             (for [[selector-list body] (rule-blocks css)
                   :let  [decls (fill-declarations body)]
                   :when (seq decls)
                   selector (selectors selector-list)]
               [selector decls])))))
