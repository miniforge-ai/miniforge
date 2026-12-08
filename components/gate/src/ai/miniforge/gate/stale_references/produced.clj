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
(ns ai.miniforge.gate.stale-references.produced
  "The keywords a Clojure file produces on any platform: those it writes
   as data (in a map literal, as an `assoc` or `update` argument, in a
   `def`'s value, or as a branch's value in one of those) or takes as its
   API (the keys its fns destructure, a `defmethod` dispatch value), as
   against those it only reads or passes to a function."
  (:require [ai.miniforge.gate.stale-references.positions :as positions]
            [clojure.string :as str]
            [edamame.core :as edamame]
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

(defn ^{:stratum 0} form-keywords
  "The keywords FORM produces, DATA? true when FORM is written as data:
   a keyword written, and the keys a fn form destructures."
  [data? form]
  (if (keyword? form)
    (when data? [form])
    (concat (positions/param-keywords-of form) (mapcat #(apply form-keywords %) (positions/children data? form)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-forms
  "CONTENT's forms, or nil when edamame cannot read it."
  [content]
  (try+
    (edamame/parse-string-all content read-opts)
    (catch [:type :edamame/error] _ nil)
    ;; tools.reader, which reads strings and characters, refuses a bad
    ;; escape with its own ex-info.
    (catch [:type :reader-exception] _ nil)
    ;; A regex literal that does not compile, or a number that does not parse.
    (catch IllegalArgumentException _ nil)))

(defn ^{:stratum 1} conditional-features
  "The features the reader conditionals in FORMS name, at any depth,
   `:default` (which every platform reads) aside."
  [forms]
  (let [named #(take-nth 2 (:form %))]
    (disj (into #{} (comp (filter reader-conditional?) (mapcat named)) (tree-seq nested? elements forms)) :default)))

(defn ^{:stratum 1} named-keywords
  "The keywords FORM names, read or written, on any platform: each keyword
   in it, and each key a map in it destructures (`{:keys [status]}`),
   whatever its position."
  [form]
  (let [nodes        (tree-seq nested? elements form)
        destructured (mapcat positions/entry-keys (mapcat seq (filter map? nodes)))]
    (filter keyword? (concat nodes destructured))))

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

(defn ^{:stratum 2} tokens
  "The tokens CONTENT produces: the def'd names among CANDIDATES (the
   keywords and def'd names found in it), and each keyword
   `form-keywords` finds in CONTENT as some platform reads it
   (`feature-sets`), named in its text or not (`{:keys [status]}`), an
   auto-resolved one (`::k`), whose namespace the read leaves as `::`
   and its alias, aside. All of CANDIDATES when edamame cannot read
   CONTENT."
  [content candidates]
  (if-let [forms (read-forms content)]
    (let [platforms (feature-sets (conditional-features forms))
          read-as   (for [platform platforms form forms read (platform-reads platform form)] read)
          keywords  (map str (mapcat #(form-keywords false %) read-as))
          produced  (remove #(str/starts-with? % "::") keywords)]
      (into (set produced) (remove #(str/starts-with? % ":")) candidates))
    candidates))

(defn ^{:stratum 2} names
  "The keywords CONTENT names (`named-keywords`), none when edamame cannot
   read it."
  [content]
  (into #{} (comp (mapcat named-keywords) (map str)) (read-forms content)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A branch's values in a map are written; a key passed to `get` is read
  (form-keywords false '(defn f [m ok?] {:status (if ok? :pending :done) :v (get m :k)}))
  ;; => (:status :pending :done :v)

  ;; A reader conditional reads as the branch a platform picks
  (platform-reads #{:cljs} [:a (reader-conditional '(:clj :b :cljs :c) false)])
  ;; => [[:a :c]]

  ;; Of the candidates, the def'd name and the written key
  (tokens "(defn f [m] {:status (:k m)})" #{":status" ":k" "f"})
  ;; => #{"f" ":status"}

  ;; A key the fn destructures by symbol, which no candidate names
  (tokens "(defn check [{:keys [status]}] status)" #{":keys" "check"})
  ;; => #{"check" ":status"}

  ;; A key destructured in a let is named, though not produced
  (names "(defn render [opts] (let [{:keys [class]} opts] class))")
  ;; => #{":keys" ":class"}

  ;; Unreadable content keeps every candidate
  (tokens "(defn f [m] {:status (:k m)" #{":status" ":k"})
  ;; => #{":k" ":status"}

  :leave-this-here)
