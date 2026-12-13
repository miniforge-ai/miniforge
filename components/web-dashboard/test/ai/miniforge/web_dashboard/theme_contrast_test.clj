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
   surface, status colors against their badge chips, in the light, dark and
   high-contrast themes. Also checks every `var(--…)` the stylesheet uses is
   defined, and that status tints mix with a surface, not `transparent`."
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

(def ^{:stratum 0} chip-tint
  "Share of the status color in a badge chip's background."
  0.2)

(def ^{:stratum 0} danger-button-tint
  "Share of the error color in `.btn-danger`'s hover background."
  0.15)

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

(defn ^{:stratum 1} chip-pairs
  "[label foreground background] for each status color on its badge chip,
   the brand label on the primary action, and `.btn-danger` on its hover."
  [palette]
  (let [color     (partial resolve-token palette)
        secondary (color "--bg-secondary")
        error     (color "--color-status-error")]
    (concat
     (for [status status-tokens]
       [(str status " on its chip")
        (color status)
        (cm/srgb-mix (color status) chip-tint secondary)])
     [["--text-on-brand on --color-brand-primary"
       (color "--text-on-brand")
       (color "--color-brand-primary")]
      [".btn-danger on its hover"
       error
       (cm/srgb-mix error danger-button-tint (color "--bg-tertiary"))]])))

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
      (testing (str "given the " (name theme) " theme → badge chips and buttons read")
        (is (empty? (failing-pairs (chip-pairs (theme-palette css theme)))))))))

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
