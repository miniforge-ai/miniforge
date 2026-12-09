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
(ns ai.miniforge.gate.stale-references.platform
  "How each platform reads a Clojure file: its forms, read with every
   syntax and reader conditionals kept (`read-forms`), and each
   conditional resolved to the branch a set of features picks
   (`platform-reads`)."
  (:require [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-opts
  "edamame options that read any Clojure source: every syntax, reader
   conditionals kept, aliases and tagged literals left unresolved but
   distinct (an auto-resolved keyword's namespace is `::` and its alias,
   which no written keyword's can be)."
  {:all          true
   :read-cond    :preserve
   :auto-resolve #(symbol (str "::" %))
   :readers      (fn [tag] #(tagged-literal tag %))})

(def ^{:stratum 0} nested?
  "Whether a form holds others: a collection, tagged literal or reader
   conditional."
  (some-fn coll? tagged-literal? reader-conditional?))

(defn ^{:stratum 0} elements
  "The forms collection, tagged literal or reader conditional FORM holds:
   a map's keys and values in turn, a payload, a conditional's features
   and branches."
  [form]
  (cond
    (map? form)                                            (apply concat form)
    (or (tagged-literal? form) (reader-conditional? form)) [(:form form)]
    :else                                                  (seq form)))

(defn ^{:stratum 0} rebuilt
  "A form of collection or tagged literal FORM's kind holding CHILDREN, in
   `elements` order."
  [form children]
  (cond
    (tagged-literal? form) (tagged-literal (:tag form) (first children))
    (map? form)            (into {} (map vec) (partition 2 children))
    (vector? form)         (vec children)
    (set? form)            (set children)
    :else                  (apply list children)))

(defn ^{:stratum 0} conditional-reads
  "What reader conditional RC reads as on a platform with FEATURES: the
   first branch named by one of them or `:default` (its elements for a
   `#?@` whose branch is a list or vector, as Clojure requires), nothing
   when no branch is named so."
  [features rc]
  (let [named? #(or (contains? features (first %)) (= :default (first %)))
        chosen (first (filter named? (partition 2 (:form rc))))]
    (cond
      (nil? chosen)                                        nil
      (and (:splicing? rc) (sequential? (second chosen))) (second chosen)
      :else                                                [(second chosen)])))

(defn ^{:stratum 0} feature-sets
  "Every subset of FEATURES: each platform's features, as far as reader
   conditionals that name only FEATURES can tell platforms apart."
  [features]
  (reduce (fn [sets feature] (into sets (map #(conj % feature)) sets)) #{#{}} features))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-forms
  "CONTENT's forms, or nil when edamame cannot read it."
  [content]
  (try+
    (edamame/parse-string-all content read-opts)
    ;; edamame and tools.reader refuse syntax with an ex-info, whose data
    ;; `try+` matches (`map?`). Other text fails with a JVM exception: a
    ;; regex, radix number or ratio the JVM refuses (`#"["`, `2r102`,
    ;; `1/0`), a `#` before a number (`#14`). Either way CONTENT cannot be
    ;; read.
    (catch map? _ nil)
    (catch Exception _ nil)))

(defn ^{:stratum 1} conditional-features
  "The features the reader conditionals in FORMS name, at any depth,
   `:default` (which every platform reads) aside."
  [forms]
  (let [named #(take-nth 2 (:form %))]
    (disj (into #{} (comp (filter reader-conditional?) (mapcat named)) (tree-seq nested? elements forms)) :default)))

(defn ^{:stratum 1} platform-reads
  "The forms FORM reads as on a platform with FEATURES (none, or several
   for a `#?@`): each reader conditional in it, at any depth, replaced by
   what it reads as (`conditional-reads`)."
  [features form]
  (cond
    (reader-conditional? form)               (mapcat #(platform-reads features %) (conditional-reads features form))
    (or (coll? form) (tagged-literal? form)) [(rebuilt form (mapcat #(platform-reads features %) (elements form)))]
    :else                                    [form]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} platform-forms
  "FORMS as each platform reads them (`platform-reads`), once for each set
   of the features their reader conditionals name (`feature-sets`)."
  [forms]
  (for [platform (feature-sets (conditional-features forms))
        form     forms
        read     (platform-reads platform form)]
    read))

(defn ^{:stratum 2} clj-forms
  "CONTENT's forms as Clojure on the JVM loads them: each reader
   conditional resolved to the branch the `:clj` feature picks
   (`platform-reads`). Nil when there is no CONTENT or edamame cannot
   read it."
  [content]
  (some->> content
           read-forms
           (mapcat #(platform-reads #{:clj} %))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; The features a file's reader conditionals name
  (conditional-features (read-forms "#?(:clj :a :cljs :b :default :c)"))
  ;; => #{:clj :cljs}

  ;; A reader conditional reads as the branch a platform picks
  (platform-reads #{:cljs} [:a (reader-conditional '(:clj :b :cljs :c) false)])
  ;; => [[:a :c]]

  ;; A file's forms as each platform reads them
  (set (platform-forms (read-forms "#?(:clj :b :cljs :c)")))
  ;; => #{:b :c}

  ;; The forms Clojure on the JVM loads
  (clj-forms "#?(:clj :b :cljs :c) :d")
  ;; => (:b :d)

  :leave-this-here)
