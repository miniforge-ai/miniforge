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
(ns ai.miniforge.publish-effect.text
  "Whether the text of a value says all there is of it. Keys and hashes are
   made of such text, so two values must never share one."
  (:require
   [clojure.edn :as edn]
   [clojure.walk :as walk])
  (:import
   (java.nio.charset StandardCharsets)
   (java.util Date)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} encodable?
  "Whether UTF-8 can hold `text`. It encodes a lone surrogate as a question
   mark."
  [^String text]
  (= text (String. (.getBytes text StandardCharsets/UTF_8) StandardCharsets/UTF_8)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reads-back?
  "Whether `text`, the canonical EDN of `value`, reads back as that value.
   The symbol `nil`, for one, prints as nil. An instant reads back as a date,
   and the text has the parts that a date lacks."
  [value text]
  (let [dated (walk/postwalk #(if (inst? %) (Date. (long (inst-ms %))) %) value)]
    (and (encodable? text)
         (= dated (edn/read-string text)))))

(comment
  (reads-back? 'nil "nil"))
