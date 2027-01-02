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
(ns ai.miniforge.phase.guidance.coverage
  "Receipts for complete, reviewed instructions in a numbered policy block."
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.phase.guidance.render :as render]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} instruction [id text]
  (str "[" id "] " text))

(defn- ^{:stratum 0} rendered-entry [line]
  (when-let [[_ id text] (re-matches #"\d+\. \[([a-z0-9.-]+)\](?: (.*))?" line)]
    [id (hash/content-hash text)]))

(defn- ^{:stratum 0} missing-id [observed [id digest]]
  (when-not (= [digest] (get observed id)) id))

(defn- ^{:stratum 0} candidate [format-block required optional n]
  (format-block (into required (take n optional))))

(defn- ^{:stratum 0} refusal [{:keys [chars limit missing required covered?]} instructions]
  (cond
    (> chars limit) :budget-exhausted
    (seq missing) :missing-obligation
    (not= (set (keys instructions)) required) :unreviewed-obligation
    (not covered?) :invalid-rendering))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fit [format-block required optional limit]
  (loop [n (count optional)]
    (let [block (candidate format-block required optional n)]
      (if (or (zero? n) (<= (count block) limit))
        [block (vec (take n optional))]
        (recur (dec n))))))

(defn- ^{:stratum 1} assess-block
  "Check the numbered lines actually rendered against independent ID → text digest pins.
   A duplicate ID cannot witness its own coverage."
  [pins block limit optional]
  (let [entries (keep rendered-entry (str/split-lines (str block)))
        observed (update-vals (group-by first entries) #(mapv second %))
        missing (into (sorted-set) (keep (partial missing-id observed)) pins)
        required (into (sorted-set) (keys pins))
        chars (count block)
        fits? (<= chars limit)
        covered? (boolean (and fits? (empty? missing) (render/canonical-block? required optional block)))
        digest (hash/content-hash block)]
    {:required required :missing missing :chars chars :limit limit
     :digest digest :covered? covered?}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} assess [pins block limit]
  (assess-block pins block limit []))

(defn ^{:stratum 2} assemble
  "Fit whole optional entries after all required clauses. Withhold the block on
   overflow or missing evidence. The receipt refers only to prompt assembly."
  [format-block limit pins instructions optional]
  (let [required (mapv (partial apply instruction) (sort-by key instructions))
        [block retained] (fit format-block required optional limit)
        receipt (assess-block pins block limit retained)
        reason (refusal receipt instructions)
        evidence (assoc receipt :covered? (nil? reason))]
    (if reason
      {:refusal reason :receipt evidence}
      {:addendum block :receipt receipt})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (assess {} nil 0))
