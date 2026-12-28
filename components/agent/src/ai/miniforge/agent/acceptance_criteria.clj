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
(ns ai.miniforge.agent.acceptance-criteria
  "A task's acceptance criteria as the agents' prompts show them."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bullet-text
  "CRITERION with its later lines, after LF, CRLF or a bare CR, indented
   under its bullet, so a multi-line criterion stays one bullet."
  [criterion]
  (str/replace criterion #"\r\n|\r|\n" "\n  "))

(defn ^{:stratum 0} items
  "A task's acceptance criteria as trimmed, non-blank strings, in order. A
   plan written by hand may give one criterion as a lone string; it is one
   item. A spec may write one as a map, such as `{:criterion s
   :verification s}`; it is printed whole. Other non-strings and blank
   entries are dropped. Trimming keeps a leading or trailing newline from
   rendering an empty bullet or a blank line. Nil when none remain or
   CRITERIA is neither a string nor a collection."
  [criteria]
  (->> (cond (string? criteria) [criteria]
             (coll? criteria) criteria)
       (keep #(cond (string? %) (not-empty (str/trim %))
                    (map? %)    (pr-str %)))
       seq))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (map bullet-text (items ["The gate passes" " " "A new test\ncovers it"]))
  :leave-this-here)
