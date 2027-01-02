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
   the text of each file it cites: the change's copy, or the repository's for a file it
   left alone. That file shows only a criterion met before the change, so may not cite a
   use of a var or method a changed file defines: a test in the change shows that. A
   name qualified with `.` or `::`, as `core.run_checks`, `::run` or `a.core.run`, or a
   record's constructor, as `Job.`, counts as its last part, and a changed file not read
   as Clojure forms as defining each whole word it holds. Only in a Clojure file does a
   leading `:` mark a keyword, which names no definition."
  (:require [ai.miniforge.agent.reviewer.source-forms :as forms]
            [ai.miniforge.agent.reviewer.source-prefixes :as prefixes]
            [ai.miniforge.agent.reviewer.source-text :as text]
            [ai.miniforge.agent.scope-paths :as paths]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private qualifier
  "What joins a qualifier to the name it qualifies, as in `core.run_checks`, `::run`
   or `a.core.run`, or ends a constructor's name, as in `Job.`."
  #"\.|::")

(def ^{:stratum 0} ^:private required-keys
  "The entry keys each kind of evidence must give."
  {:behavior [:file :quote :name]
   :code     [:file :name]
   :file     [:file]})

(defn- ^{:stratum 0} given? [value]
  (not (str/blank? (some-> value str))))

(defn- ^{:stratum 0} test-shown? [content parsed cited]
  (if parsed (contains? (forms/test-names parsed) cited) (text/word-in? content cited)))

(defn- ^{:stratum 0} live-use? [content parsed spans cited]
  (if parsed
    (let [starts (text/line-starts content)]
      (boolean (some #(text/within? spans (text/offsets starts %)) (forms/uses parsed (symbol cited)))))
    (boolean (some (fn [[from to]] (text/word-in? (subs content from to) cited)) spans))))

(defn- ^{:stratum 0} definitions
  ([form] (definitions any? form))
  ([defines? form]
   (let [found (when (some-> (forms/definition form) first name defines?) (forms/definition form))
         inner (if (and (seq? form) (not= 'do (first form))) forms/definition-heads defines?)]
     (cond
       (forms/core-form? #{"comment" "quote"} form) nil
       (forms/core-form? #{"syntax-quote"} form)    (mapcat #(definitions inner %) (prefixes/unquoted form))
       (coll? form)                                 (concat (some-> found vector) (forms/defined-methods form) (mapcat #(definitions inner %) (cond->> form found (drop 2))))))))

(defn- ^{:stratum 0} criterion-finding [n entries check]
  (let [problems (map check entries)]
    (cond
      (empty? entries)         {:criterion n :problem :criterion/no-evidence}
      (not-any? nil? problems) {:criterion n :problem (first problems) :entry (first entries)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} defined-in [texts]
  (let [readings (for [[path content] texts] [content (when (forms/clojure-path? path) (forms/read-forms content))])
        names    (set (for [[_ parsed] readings [_ bound] (mapcat definitions parsed)] (name bound)))
        unread   (keep (fn [[content parsed]] (when (nil? parsed) content)) readings)]
    (fn [cited] (let [part (or (last (str/split cited qualifier)) cited)] (or (some names [cited part]) (some #(text/word-in? % part) unread))))))

(defn- ^{:stratum 1} entry-problem
  [changed unchanged defined {:keys [met? kind file] :or {kind :behavior} :as entry}]
  (let [content (or (get changed file) (get unchanged file))
        clj?    (forms/clojure-path? file)
        parsed  (when (and content clj?) (forms/read-forms content))
        cited   (some-> (:name entry) str str/trim)
        redef?  (and (not (contains? changed file)) (not (and clj? (str/starts-with? (str cited) ":"))) (some-> cited not-empty symbol name defined))
        spans   (text/spans content (:quote entry))
        code?   (= :code kind)]
    (cond
      (false? met?)                                         :criterion/unmet
      (not (contains? required-keys kind))                  :evidence/unknown-kind
      (not-every? (comp given? entry) (required-keys kind)) :evidence/incomplete
      (nil? content)                                        :evidence/file-not-found
      (= :file kind)                                        (when (str/blank? (get changed file)) :evidence/not-edited)
      (and clj? (nil? parsed))                              :evidence/unreadable
      (and code? (not (paths/test-path? file)))             :evidence/not-a-test
      code?                                                 (when-not (test-shown? content parsed cited) :evidence/test-not-in-file)
      (paths/test-path? file)                               :evidence/test-caller
      redef?                                                :evidence/changed-definition
      (empty? spans)                                        :evidence/quote-not-in-file
      (not (live-use? content parsed spans cited))          :evidence/no-live-use)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} findings
  "One finding, `{:criterion n :problem kw}`, for each of CRITERION-COUNT
   acceptance criteria that no entry of ENTRIES shows met, numbered from 1
   as the review's list numbers them; a cited criterion's finding carries
   its first entry as `:entry`. CHANGED maps each path the change touched
   to its text, UNCHANGED each cited file it left alone to the repository's
   text, and an entry's `:file` must be a key of one. A criterion is
   met when any one of its entries shows it, as when a review split into
   sessions cites it more than once.

   An entry's `:kind` says what shows its criterion met:
   - `:behavior`, the default: `:quote`, code of `:file` outside tests that
     uses `:name`, a var or keyword, other than to define it. A Clojure
     file is read as forms, so the quote must match live code: not a
     comment, a string, a `#_` form or a rich comment block. Any other
     file is matched as text, where `:name` need only be a whole word of
     the quote.
   - `:code`: `:name`, a `deftest` in `:file`, a test file.
   - `:file`: `:file` itself, a file the change added or edited, not deleted."
  [criterion-count entries changed unchanged]
  (let [cited (group-by :criterion entries)
        check (partial entry-problem changed unchanged (defined-in changed))]
    (vec (keep #(criterion-finding % (get cited %) check) (range 1 (inc criterion-count))))))

;; Rich comment
(comment
  (findings 1 [{:criterion 1 :met? true :file "src/a.clj" :quote "(b/run x)" :name "run"}]
            {"src/a.clj" "(defn go [x] (b/run x))"} {})   ; => []
  (findings 1 [{:criterion 1 :met? true :file "src/a.clj" :quote "(b/run x)" :name "run"}]
            {"src/a.clj" ";; (b/run x)"} {}))  ; => [{:criterion 1 :problem :evidence/no-live-use ...}]
