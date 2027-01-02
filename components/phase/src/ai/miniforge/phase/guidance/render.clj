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
(ns ai.miniforge.phase.guidance.render
  "Check the full numbered block independently of the formatter."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private heading
  "Pin the expected header so a formatter change cannot prepend unreviewed text."
  "\n\n## Policy Rules — Required Behaviors\n\n")

(defn- ^{:stratum 0} canonical-line? [required optional index line]
  (let [prefix (str (inc index) ". ")
        tagged? (< index (count required))]
    (and (re-matches #".+" line)
         (str/starts-with? line prefix)
         (if tagged?
           (str/starts-with? line (str prefix "[" (nth required index) "] "))
           (and (re-matches #"(?U)\d+\. [^\s\[].*" line)
                (= line (str prefix (nth optional (- index (count required))))))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} canonical-block? [required optional block]
  (let [body (when (and block (str/starts-with? block heading)) (subs block (count heading)))
        lines (butlast (str/split (str body) #"\n" -1))
        expected (+ (count required) (count optional))
        check-line (partial canonical-line? (vec required) optional)]
    (or (and (zero? expected) (nil? block))
        (and body (seq lines) (str/ends-with? body "\n") (= (count lines) expected)
             (every? identity (map-indexed check-line lines))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (canonical-block? #{} [] nil))
