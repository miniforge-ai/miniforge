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
(ns ai.miniforge.sandbox-definition.input
  "Bound the EDN subset before the recursive reader runs."
  (:require
   [clojure.edn :as edn]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io PushbackReader StringReader)
   (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} depth-ceiling
  "V1 needs four nested collections. Bound stack use even with a larger deployment limit."
  16)

(def ^{:private true :stratum 0} token
  ;; Match EDN Character/isWhitespace plus comma at all three token boundaries.
  ;; Match strings and comments as units so their contents cannot change depth.
  #"\G(?:[\p{javaWhitespace},]++|;[^\r\n]*+|\"(?:[^\"\\]++|\\[\s\S])*+\"|[\[\]{}]|:[^\p{javaWhitespace},;\"\[\]{}()@^'~\\#\x60:]++|-?(?:0|[1-9][0-9]{0,15})(?=$|[\p{javaWhitespace},;}\]]))")

(defn- ^{:stratum 0} fits? [limit text]
  (and (pos-int? limit) (string? text) (<= (count text) limit)
       (.canEncode (.newEncoder StandardCharsets/UTF_8) ^String text)
       (<= (alength (.getBytes ^String text StandardCharsets/UTF_8)) limit)))

(defn- ^{:stratum 0} single-map [text]
  (try+
    (with-open [reader (PushbackReader. (StringReader. text))]
      (let [end (Object.)
            options {:eof end}
            form (edn/read options reader)]
        (when (and (map? form) (identical? end (edn/read options reader))) form)))
    (catch RuntimeException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bounded? [depth text]
  (let [matcher (re-matcher token text)]
    (loop [offset 0 level 0]
      (cond
        (not (<= 0 level (min depth depth-ceiling))) false
        (= offset (count text)) (zero? level)
        (.find matcher) (recur (.end matcher)
                               (case (.group matcher)
                                 ("[" "{") (inc level)
                                 ("]" "}") (dec level)
                                 level))
        :else false))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} parse [{:keys [bytes depth]} text]
  (when (and (fits? bytes text) (pos-int? depth) (bounded? depth text))
    (single-map text)))
