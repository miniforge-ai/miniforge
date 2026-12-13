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
(ns ai.miniforge.web-dashboard.contrast-math
  "WCAG 2.1 contrast and sRGB mixing for #rrggbb colors, as used by the
   stylesheet contrast test. The numeric constants are those of the WCAG 2.1
   definitions of relative luminance and contrast ratio."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} hex->rgb
  "An #rrggbb color as [r g b] in 0–255."
  [hex]
  (mapv #(Integer/parseInt (subs hex % (+ % 2)) 16) [1 3 5]))

(defn ^{:stratum 0} rgb->hex
  "[r g b] in 0–255 as #rrggbb."
  [rgb]
  (str "#" (str/join (map #(format "%02x" (Math/round (double %))) rgb))))

(defn ^{:stratum 0} channel-luminance
  "sRGB channel (0–255) to linear light."
  [c]
  (let [s (/ c 255.0)]
    (if (<= s 0.04045) (/ s 12.92) (Math/pow (/ (+ s 0.055) 1.055) 2.4))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} relative-luminance
  "WCAG relative luminance of an #rrggbb color."
  [hex]
  (let [[r g b] (map channel-luminance (hex->rgb hex))]
    (+ (* 0.2126 r) (* 0.7152 g) (* 0.0722 b))))

(defn ^{:stratum 1} srgb-mix
  "`color-mix(in srgb, a share, b)`: share of a, the rest b."
  [a share b]
  (rgb->hex (map #(+ (* share %1) (* (- 1 share) %2)) (hex->rgb a) (hex->rgb b))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-color
  "A declared CSS color as #rrggbb, or nil for a value this harness does not
   model. It takes a #rrggbb literal, `var(--x)` resolved by `token-color`,
   or `color-mix(in srgb, A N%, B)` of two such values. The mix is rounded to
   8-bit channels, as the browser paints it."
  [token-color value]
  (let [value       (str/trim (str value))
        [_ a pct b] (re-matches #"color-mix\(in srgb,\s*(.+?)\s+(\d+(?:\.\d+)?)%,\s*(.+)\)" value)
        token       (second (re-matches #"var\((--[\w-]+)\)" value))
        [ca cb]     (when a (map #(resolve-color token-color %) [a b]))]
    (cond
      (and ca cb) (srgb-mix ca (/ (parse-double pct) 100) cb)
      a           nil
      token       (token-color token)
      :else       (re-matches #"#\p{XDigit}{6}" value))))

(defn ^{:stratum 2} contrast-ratio
  "WCAG contrast ratio between two #rrggbb colors."
  [a b]
  (let [[hi lo] (sort > [(relative-luminance a) (relative-luminance b)])]
    (/ (+ hi 0.05) (+ lo 0.05))))
