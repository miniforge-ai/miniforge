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
  "The keywords a Clojure file produces: those it writes as data (in a map
   literal, as an `assoc` or `update` argument, in a `def`'s value) or
   takes as its API (the keys its fns destructure, a `defmethod` dispatch
   value), as against those it only reads or passes to a function."
  (:require [clojure.string :as str]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} key-writers
  "Functions that write into a map: in a call that is or passes one
   (`(assoc m :k v)`, `(swap! a assoc :k v)`), each keyword from that
   function on, and each in its data arguments, is written."
  #{'assoc 'assoc-in 'update 'update-in})

(def ^{:stratum 0} fn-heads
  "Forms whose parameter vectors are an API, each with the number of its
   leading elements (the head, a name, a dispatch value) before them."
  {'defn 2 'defn- 2 'defmacro 2 'fn 1 'defmethod 3})

(def ^{:stratum 0} read-opts
  "edamame options that read any Clojure source: every syntax, reader
   conditionals kept, aliases and tagged literals left unresolved."
  {:all          true
   :read-cond    :preserve
   :auto-resolve (constantly 'auto-resolved)
   :readers      (constantly identity)})

(defn ^{:stratum 0} core-name
  "X's name when X is a symbol that is unqualified or in clojure.core,
   else nil."
  [x]
  (when (and (symbol? x) (contains? #{nil "clojure.core"} (namespace x)))
    (symbol (name x))))

(defn ^{:stratum 0} binding-entry?
  "Whether map entry [K V] is destructuring: a binding form for a key
   (`{x :k}`), a `:keys`, `:strs` or `:syms` vector, `:as` a symbol, or
   `:or` a map of defaults."
  [[k v]]
  (or (symbol? k) (map? k) (vector? k)
      (and (keyword? k) (contains? #{"keys" "strs" "syms"} (name k)) (vector? v))
      (and (= :as k) (symbol? v))
      (and (= :or k) (map? v) (every? symbol? (keys v)))))

(defn ^{:stratum 0} param-keywords
  "The keywords parameter FORM destructures as keys, at any depth: `:k`
   in `{x :k}` and in a `:keys` vector."
  [form]
  (cond
    (vector? form) (mapcat param-keywords form)
    (map? form)    (for [[k v] form
                         kw    (if (keyword? k)
                                 (when (vector? v) v)
                                 (cons v (param-keywords k)))
                         :when (keyword? kw)]
                     kw)
    :else          nil))

(defn ^{:stratum 0} param-vectors
  "The parameter vectors of a fn form whose TAIL follows its head, name
   or dispatch value: its one vector, or one per arity `([params] ...)`."
  [tail]
  (let [tail (drop-while (complement (some-fn vector? seq?)) tail)]
    (if (vector? (first tail))
      [(first tail)]
      (keep #(when (and (seq? %) (vector? (first %))) (first %)) tail))))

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

(defn ^{:stratum 1} form-keywords
  "The keywords FORM produces, with DATA? true when FORM is a value being
   written. A destructuring map produces none; a `ns` form none."
  [data? form]
  (let [head (when (seq? form) (core-name (first form)))]
    (cond
      (keyword? form)                 (when data? [form])
      (reader-conditional? form)      (mapcat #(form-keywords data? %) (take-nth 2 (rest (:form form))))
      (map? form)                     (when-not (some binding-entry? form)
                                        (mapcat #(form-keywords true %) (apply concat form)))
      (or (vector? form) (set? form)) (mapcat #(form-keywords data? %) form)
      (not (seq? form))               nil
      (= 'ns head)                    nil
      (#{'def 'defonce} head)         (mapcat #(form-keywords true %) (drop 2 form))
      (fn-heads head)                 (concat (mapcat param-keywords (param-vectors (drop (fn-heads head) form)))
                                              (when (= 'defmethod head) (form-keywords true (nth form 2 nil)))
                                              (mapcat #(form-keywords false %) form))
      :else                           (let [[call writes] (split-with #(not (key-writers (core-name %))) form)]
                                        (concat (mapcat #(form-keywords false %) call)
                                                (mapcat #(form-keywords true %) writes))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} tokens
  "Of CANDIDATES, the keywords and def'd names found in CONTENT, those
   CONTENT produces: every def'd name, and each keyword `form-keywords`
   finds. All of CANDIDATES when edamame cannot read CONTENT."
  [content candidates]
  (if-let [forms (read-forms content)]
    (let [produced (into #{} (comp (mapcat #(form-keywords false %)) (map str)) forms)]
      (into #{} (filter #(or (not (str/starts-with? % ":")) (contains? produced %))) candidates))
    candidates))
