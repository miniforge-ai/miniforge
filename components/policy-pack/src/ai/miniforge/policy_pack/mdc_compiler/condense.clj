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
(ns ai.miniforge.policy-pack.mdc-compiler.condense
  "Text-condensation primitives shared by the MDC compiler's prose and
   bullet-list trimming: whole-sentence truncation, bullet-line
   detection, and per-shape (prose vs. bulleted) condensation to a
   target length. Split out of `ai.miniforge.policy-pack.mdc-compiler`
   (rule 210: slice 3/6 of the same split train as
   `mdc-compiler.frontmatter-values`/`mdc-compiler.frontmatter`,
   miniforge#1729/#1732 — same approach as the dag-orchestrator split,
   miniforge#1485, and the workflow-runner split, miniforge#1662).
   This chain — not the frontmatter grammar — was the parent
   namespace's real bottleneck: `condense-to-length` sat 3 layers deep
   on its own, and everything downstream (`extract-agent-behavior`,
   `mdc->rule`, `compile-standards-pack`) rode on top of that depth."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sentences-within
  "Largest prefix of `text` made of whole sentences (split on `.!?` +
   whitespace) that fits within `target-length`, rejoined with single
   spaces; \"\" when the first sentence alone overflows. A list item's
   leading number (`2.`) belongs to its first sentence, so it is never
   kept alone."
  [text target-length]
  (let [number-only?  #(re-matches #"\s*\d+\." %)
        [lead & more] (str/split text #"(?<=[.!?])\s+")
        sentences     (if (and more (number-only? lead))
                        (cons (str lead " " (first more)) (rest more))
                        (cons lead more))]
    (reduce (fn [acc s]
              (let [candidate (if (str/blank? acc) s (str acc " " s))]
                (if (> (count candidate) target-length) (reduced acc) candidate)))
            ""
            sentences)))

(def ^{:stratum 0} ^:private bullet-line-pattern
  "Markdown list-item line: leading whitespace, then either `-` / `*`
   or a numbered prefix like `1.` / `42.`, then a space. Numbered
   prefixes are recognized so MDC authors can write `1. … 2. …` lists
   in `## Agent behavior` sections without the compiler silently
   falling through to prose-mode condensation and truncating
   mid-sentence (regression observed on the dewey-211
   `clojure-exception-handling` rule, copilot review on
   miniforge#765)."
  #"^\s*(?:[-*]|\d+\.)\s+.*")

(defn- ^{:stratum 0} list-item-step
  "One line's step in `list-items`: a line matching ITEM-START (the caller
   passes `bullet-line-pattern`) opens an item, keeping its indent; an
   indented line continues an open item, trimmed and joined on with a
   space; any other line closes it."
  [item-start {:keys [items open?] :as acc} line]
  (let [continues? (re-find #"^\s+\S" line)]
    (cond
      (re-matches item-start line)
      {:items (conj items (str/trimr line)) :open? true}

      (and open? continues?)
      (assoc acc :items (conj (pop items) (str (peek items) " " (str/trim line))))

      :else (assoc acc :open? false))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} bullet-line?
  "True when `line` is a markdown list-item — `-`/`*` bullet OR
   numbered prefix."
  [line]
  (boolean (re-matches bullet-line-pattern line)))

(defn ^{:stratum 1} list-items
  "The list items of LINES, each one string: a list-item line (see
   `bullet-line-pattern`), keeping its indent so a nested item stays
   nested, and the indented lines after it that continue it, each trimmed
   and joined on with a single space. A blank or unindented line ends an
   item; lines outside every item are dropped."
  [lines]
  (:items (reduce (partial list-item-step bullet-line-pattern)
                  {:items [] :open? false}
                  lines)))

(defn- ^{:stratum 1} keep-whole-sentences
  "`sentences-within`, falling back to a hard character cut ONLY when the
   first sentence alone already overflows — so a normal directive never
   ends mid-word."
  [text target-length]
  (let [condensed (sentences-within text target-length)]
    (if (str/blank? condensed)
      (subs text 0 (min (count text) target-length))
      condensed)))

(defn- ^{:stratum 1} with-partial-item
  "HEAD, the whole list items that fit, then on a new line the whole
   sentences of the next ITEM that fit in what is left of target-length;
   HEAD alone when none fits."
  [head item target-length]
  (let [more (sentences-within item (- target-length (count head) 1))]
    (if (str/blank? more)
      head
      (str head "\n" more))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} condense-prose
  "Keep complete sentences up to target-length, falling back to hard truncation."
  [text target-length]
  (keep-whole-sentences (str/replace text #"\n+" " ") target-length))

(defn ^{:stratum 2} condense-bullets
  "The first 3 list items (`list-items`), each whole with its continuation
   lines. When they exceed target-length: the leading items that fit, then
   whole sentences of the next (`with-partial-item`); when even the first
   item does not fit, its whole sentences that do (a raw char cut here once
   shipped a truncated `named-constants` directive ending \"The on\" —
   copilot review on miniforge#1302). The directive never ends on a
   dangling `2.`."
  [lines target-length]
  (let [joined  #(str/trim (str/join "\n" %))
        items   (vec (take 3 (list-items lines)))
        fitting (last (filter #(<= (count (joined %)) target-length)
                              (rest (reductions conj [] items))))]
    (cond
      (nil? fitting)    (keep-whole-sentences (str/trim (first items)) target-length)
      (= fitting items) (joined fitting)
      :else             (with-partial-item (joined fitting) (nth items (count fitting))
                          target-length))))
