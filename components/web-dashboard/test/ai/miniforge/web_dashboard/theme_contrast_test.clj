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
(ns ai.miniforge.web-dashboard.theme-contrast-test
  "Contrast contract for the dashboard stylesheet: text tokens against every
   surface, and every rule that sets both a text color and a fill, read from
   its own declarations, in the light, dark and high-contrast themes. Also
   checks every `var(--…)` the stylesheet uses is defined, and that status
   tints mix with a surface, not `transparent`."
  (:require [ai.miniforge.web-dashboard.contrast-math :as cm]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stylesheet-resource
  "The dashboard stylesheet on the classpath."
  "public/css/app.css")

(def ^{:stratum 0} min-text-contrast
  "WCAG 2.1 AA minimum for normal-size text."
  4.5)

(def ^{:stratum 0} non-fill-values
  "Declared values that give a rule no text-on-fill pair of its own: no fill,
   or a text color taken from the parent. Any other value the harness cannot
   resolve, such as `white`, fails the test."
  #{"transparent" "none" "inherit"})

(def ^{:stratum 0} surface-tokens
  "Backgrounds that text sits on."
  ["--bg-primary" "--bg-secondary" "--bg-tertiary" "--bg-hover"])

(def ^{:stratum 0} status-tokens
  "Status colors, used as text and as badge-chip tints."
  ["--color-status-success" "--color-status-warning" "--color-status-error"
   "--color-status-info" "--color-status-running"])

(def ^{:stratum 0} plain-text-tokens
  "Text colors other than the status colors."
  ["--text-primary" "--text-secondary" "--text-muted" "--color-brand-secondary"])

(def ^{:stratum 0} root-selector
  "The first `:root` block holds the themed color tokens."
  ":root")

(def ^{:stratum 0} theme-blocks
  "Theme name → [selector whose block overrides the root tokens, light-dark()
   side]. High contrast is a dark color scheme."
  {:light         [nil :light]
   :dark          [nil :dark]
   :high-contrast ["[data-theme=\"high-contrast\"]" :dark]})

(defn ^{:stratum 0} block-body
  "Text of the first `selector { … }` block in css, up to its closing brace."
  [css selector]
  (let [start (str/index-of css (str selector " {"))]
    (subs css start (str/index-of css "\n}" start))))

(defn ^{:stratum 0} declared-tokens
  "Custom properties declared in text, as a map of name → raw value."
  [text]
  (into {} (map (fn [[_ k v]] [k (str/trim v)]))
        (re-seq #"(--[\w-]+):\s*([^;]+);" text)))

(defn ^{:stratum 0} rule-blocks
  "[selector body] for each innermost `selector { body }` in css, with
   comments removed and the selector's whitespace collapsed."
  [css]
  (for [[_ selector body] (re-seq #"([^{}]+)\{([^{}]*)\}" (str/replace css #"(?s)/\*.*?\*/" ""))]
    [(str/join " " (str/split (str/trim selector) #"\s+")) body]))

(defn ^{:stratum 0} declaration
  "The value of property prop in a rule body, or nil, also for a nil body."
  [body prop]
  (some->> body (re-find (re-pattern (str "(?<![-\\w])" prop ":\\s*([^;]+);"))) second str/trim))

(defn ^{:stratum 0} resolve-token
  "A token's #rrggbb value in palette, following var() and light-dark(), or
   nil for a value this harness does not model."
  [{:keys [tokens side] :as palette} token]
  (let [value (get tokens token "")]
    (if-let [[_ ref] (re-matches #"var\((--[\w-]+)\)" value)]
      (resolve-token palette ref)
      (if-let [[_ light dark] (re-matches #"light-dark\((#\p{XDigit}{6}),\s*(#\p{XDigit}{6})\)" value)]
        (if (= side :light) light dark)
        (re-matches #"#\p{XDigit}{6}" value)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stylesheet
  "The stylesheet's text."
  []
  (slurp (io/resource stylesheet-resource)))

(defn ^{:stratum 1} theme-palette
  "Raw token values for theme, with its light-dark() side."
  [css theme]
  (let [[selector side] (get theme-blocks theme)
        root            (declared-tokens (block-body css root-selector))
        overrides       (if selector (declared-tokens (block-body css selector)) {})]
    {:tokens (merge root overrides) :side side}))

(defn ^{:stratum 1} text-on-surface-pairs
  "[label foreground background] for every text token on every surface."
  [palette]
  (for [text    (concat plain-text-tokens status-tokens)
        surface surface-tokens]
    [(str text " on " surface)
     (resolve-token palette text)
     (resolve-token palette surface)]))

(defn ^{:stratum 1} declared-fill-pairs
  "[selector foreground background] for each rule that sets both a text
   color and a background, resolved from the rule's own declarations, plus
   `.btn-danger` text on the `.btn-danger:hover` fill. Only a rule using one
   of `non-fill-values` is left out."
  [css palette]
  (let [color  (partial cm/resolve-color (partial resolve-token palette))
        blocks (rule-blocks css)
        rules  (into {} blocks)]
    (concat
     (for [[selector body] blocks
           :let  [fg (declaration body "color")
                  bg (or (declaration body "background") (declaration body "background-color"))]
           :when (and fg bg (not-any? (comp non-fill-values str/lower-case) [fg bg]))]
       [selector (color fg) (color bg)])
     [[".btn-danger on .btn-danger:hover"
       (color (declaration (get rules ".btn-danger") "color"))
       (color (declaration (get rules ".btn-danger:hover") "background"))]])))

(defn ^{:stratum 1} failing-pairs
  "Pairs below the text minimum, or with a color the harness cannot resolve."
  [pairs]
  (for [[label fg bg] pairs
        :when (or (nil? fg) (nil? bg) (< (cm/contrast-ratio fg bg) min-text-contrast))]
    [label fg bg]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} text-contrast-on-every-surface-test
  (let [css (stylesheet)]
    (doseq [theme (keys theme-blocks)]
      (testing (str "given the " (name theme) " theme → every text token reads on every surface")
        (is (empty? (failing-pairs (text-on-surface-pairs (theme-palette css theme)))))))))

(deftest ^{:stratum 2} chip-contrast-test
  (let [css (stylesheet)]
    (doseq [theme (keys theme-blocks)]
      (testing (str "given the " (name theme) " theme → every rule's text reads on its own fill")
        (is (empty? (failing-pairs (declared-fill-pairs css (theme-palette css theme)))))))))

(deftest ^{:stratum 2} every-used-token-is-defined-test
  (testing "given the stylesheet → every var() it uses is declared"
    (let [css     (stylesheet)
          used    (set (map second (re-seq #"var\((--[\w-]+)" css)))
          defined (set (keys (declared-tokens css)))]
      (is (empty? (remove defined used))))))

(deftest ^{:stratum 2} status-tints-mix-with-a-surface-test
  (testing "given a status or risk tint → it mixes with a surface, so its chip has a known background"
    (is (empty? (re-seq #"color-mix\(in srgb, var\(--color-(?:status|risk)-[\w-]+\) \d+%, transparent\)"
                        (stylesheet))))))
