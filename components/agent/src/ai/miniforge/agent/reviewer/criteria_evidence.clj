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
(ns ai.miniforge.agent.reviewer.criteria-evidence
  "Checks the evidence a review cites for each acceptance criterion against
   the files the change touched. A file the change left alone is not read,
   so a caller cited there stands, unless the code it names is new: nothing
   unchanged can call that."
  (:require [ai.miniforge.agent.reviewer.source-text :as text]
            [ai.miniforge.agent.scope-paths :as paths]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private new-name-heads
  "Definition heads that bind a name the change adds. `defmethod` and the
   like extend a name that already exists."
  #{"def" "defn" "defn-" "defmacro" "defonce" "defmulti"})

(def ^{:stratum 0} ^:private required-keys
  "The entry keys each kind of evidence must give."
  {:behavior [:file :quote :name]
   :code     [:file :name]
   :file     [:file]})

(defn- ^{:stratum 0} marked-text [lines mark header]
  (->> lines
       (filter #(str/starts-with? % mark))
       (remove #(str/starts-with? % header))
       (map #(subs % 1))
       (str/join "\n")))

(defn- ^{:stratum 0} defines-name? [line cited]
  (or (str/starts-with? line ";")
      (some #(= cited (text/bare-name (second %))) (text/definitions line))))

(defn- ^{:stratum 0} test-missing? [content cited]
  (and content (not (some #{["deftest" cited]} (text/definitions content)))))

(defn- ^{:stratum 0} given? [value]
  (not (str/blank? (some-> value str))))

(defn- ^{:stratum 0} criterion-finding [n entries check]
  (let [problems (map check entries)]
    (cond
      (empty? entries)         {:criterion n :problem :criterion/no-evidence}
      (not-any? nil? problems) {:criterion n :problem (first problems) :entry (first entries)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bound-names [content]
  (set (keep (fn [[head bound]] (when (new-name-heads head) bound)) (text/definitions content))))

(defn- ^{:stratum 1} entry-problem
  [changed new-names {:keys [met? kind file] :or {kind :behavior} :as entry}]
  (let [content (some-> (get changed file) text/squeeze)
        cited   (some-> (:name entry) str text/bare-name)
        line    (text/squeeze (:quote entry))
        code?   (= :code kind)]
    (cond
      (false? met?)                                         :criterion/unmet
      (not (contains? required-keys kind))                  :evidence/unknown-kind
      (not-every? (comp given? entry) (required-keys kind)) :evidence/incomplete
      (= :file kind)                                        (when-not content :evidence/file-not-in-change)
      (and code? (not (paths/test-path? file)))             :evidence/not-a-test
      code?                                                 (when (test-missing? content cited) :evidence/test-not-in-file)
      (paths/test-path? file)                               :evidence/test-caller
      (not (text/uses? line cited))                         :evidence/name-not-in-quote
      (defines-name? line cited)                            :evidence/definition-quoted
      (and content (not (text/quoted-in? content line)))    :evidence/quote-not-in-file
      (and (nil? content) (contains? new-names cited))      :evidence/unchanged-caller)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} defined-names
  "The names a change defines anew, from FILES, its `{:path :content
   :action}` entries, and BASE-DIFF, its unified diff of the files its base
   already had: what a created file or an added line binds, less what a
   removed line binds, so a definition the change only edits or moves is
   not new. Nil BASE-DIFF adds and removes nothing."
  [files base-diff]
  (let [lines   (str/split-lines (str base-diff))
        created (mapcat (comp bound-names :content) (filter #(= :create (:action %)) files))
        added   (bound-names (marked-text lines "+" "+++"))
        removed (bound-names (marked-text lines "-" "---"))]
    (set (remove removed (concat created added)))))

(defn ^{:stratum 2} findings
  "One finding, `{:criterion n :problem kw}`, for each of CRITERION-COUNT
   acceptance criteria that no entry of ENTRIES shows met, numbered from 1
   as the review's list numbers them; a cited criterion's finding carries
   its first entry as `:entry`. CHANGED maps each path the change touched
   to its text, and NEW-NAMES are the names it defines anew
   (`defined-names`). A criterion is met when any one of its entries shows
   it, as when a review split into sessions cites it more than once.

   An entry's `:kind` says what shows its criterion met:
   - `:behavior`, the default: `:quote`, a line of `:file` outside tests
     that uses `:name`, the code that meets it, without defining it.
   - `:code`: `:name`, a `deftest` in `:file`, a test file.
   - `:file`: `:file` itself, a file the change touched."
  [criterion-count entries changed new-names]
  (let [cited (group-by :criterion entries)
        check (partial entry-problem changed new-names)]
    (vec (keep #(criterion-finding % (get cited %) check) (range 1 (inc criterion-count))))))

;; Rich comment
(comment
  (findings 1 [{:criterion 1 :met? true :file "src/a.clj" :quote "(b/run x)" :name "run"}]
            {"src/a.clj" "(defn go [x] (b/run x))"} #{})   ; => []
  (defined-names [{:path "src/a.clj" :action :create :content "(defn go [])"}] nil))  ; => #{"go"}
