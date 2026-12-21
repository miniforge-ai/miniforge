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
(ns ai.miniforge.agent.reviewer.addendum
  "Reviewer session system prompts: one per review, or one per chunk of the
   compiled policy/knowledge addendum when the whole addendum overflows."
  (:require
   [ai.miniforge.agent.reviewer.window :as window]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} addendum-units
  "Split a policy/knowledge addendum at natural markdown paragraph
   boundaries. The greedy packer below preserves these units whenever
   possible and only falls back to character chunks for a single oversized
   paragraph."
  [addendum]
  (->> (str/split (or addendum "") #"\n{2,}")
       (remove str/blank?)
       vec))

(defn- ^{:stratum 0} split-oversized-addendum-unit
  [base-system unit user-prompt effective-window]
  (loop [remaining unit
         chunks []]
    (cond
      (str/blank? remaining)
      chunks

      (window/fits-effective-window? (str base-system remaining) user-prompt effective-window)
      (conj chunks remaining)

      :else
      (let [n (window/max-fitting-prefix-length base-system remaining user-prompt effective-window)]
        (when (pos? n)
          (recur (subs remaining n)
                 (conj chunks (subs remaining 0 n))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} split-addendum-into-fitting-chunks
  "Return addendum chunks that each fit with the base system and user prompt,
   or nil when even the base system plus user prompt is over budget."
  [base-system addendum user-prompt effective-window]
  (when (and (not (str/blank? addendum))
             (window/fits-effective-window? base-system user-prompt effective-window))
    (loop [remaining (addendum-units addendum)
           current ""
           chunks []]
      (if (empty? remaining)
        (cond-> chunks
          (not (str/blank? current)) (conj current))
        (let [unit (first remaining)
              more (rest remaining)
              candidate (if (str/blank? current)
                          unit
                          (str current "\n\n" unit))]
          (cond
            (window/fits-effective-window? (str base-system candidate) user-prompt effective-window)
            (recur more candidate chunks)

            (not (str/blank? current))
            (recur remaining "" (conj chunks current))

            :else
            (when-let [oversized-chunks
                       (seq (split-oversized-addendum-unit
                             base-system unit user-prompt effective-window))]
              (recur more "" (into chunks oversized-chunks)))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} review-session-systems
  "Resolve the system prompts to use for the review. Most reviews use one
   system prompt. If the compiled policy/knowledge addendum pushes the shed
   prompt over budget, split that addendum across multiple LLM sessions so
   every compiled rule is still applied."
  [base-system behavior-addendum user-prompt prompt-budget]
  (if-not (:over-after-shed? prompt-budget)
    [(str base-system behavior-addendum)]
    (when-let [chunks (seq (split-addendum-into-fitting-chunks
                            base-system behavior-addendum user-prompt
                            (:effective-window prompt-budget)))]
      (mapv #(str base-system %) chunks))))
