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
(ns ai.miniforge.agent.reviewer.source-forms
  "Reads Clojure source as forms, so a comment, a string, a `#_` form or a
   rich comment block never counts as code: the tests a file defines, and
   where its live code uses a name."
  (:require [clojure.string :as str]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private clojure-extensions
  "Extensions of the files read as Clojure forms; any other file is read as
   text."
  #{"bb" "clj" "cljc" "cljd" "cljs" "edn"})

(def ^{:stratum 0} ^:private skipped-heads
  "Heads of forms that name code without running it: a namespace's
   requires, a forward declaration, a rich comment block."
  #{'comment 'declare 'ns})

(defn- ^{:stratum 0} located [{:keys [obj loc]}]
  (cond
    (symbol? obj)  (with-meta obj loc)
    (keyword? obj) (with-meta (symbol (str obj)) loc)
    :else          obj))

(defn ^{:stratum 0} definition
  "`[head bound]` symbols when FORM is a definition, `(defn f ...)` or any
   other list whose head names a `def` form and whose second element is a
   symbol; nil otherwise."
  [form]
  (when (and (seq? form) (symbol? (first form)) (symbol? (second form)))
    (when (str/starts-with? (name (first form)) "def") [(first form) (second form)])))

(defn- ^{:stratum 0} branches [conditional]
  (let [chosen (take-nth 2 (rest (:form conditional)))]
    (if (:splicing? conditional) (apply concat chosen) chosen)))

(defn- ^{:stratum 0} elements [form]
  (if (coll? form) (seq form) [(:form form)]))

(defn- ^{:stratum 0} same-name? [sym cited]
  (and (= (name sym) (name cited))
       (= (str/starts-with? (str sym) ":") (str/starts-with? (str cited) ":"))
       (or (nil? (namespace cited)) (= (namespace sym) (namespace cited)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private read-opts
  "edamame options that read any Clojure source: every syntax, reader
   conditionals kept, aliases and tagged literals left unresolved, and each
   symbol given its place as `{:row :col :end-row :end-col}` metadata. A
   keyword reads as the symbol of its text, `:a/b` as `:a/b`, so it has a
   place too."
  {:all          true
   :read-cond    :preserve
   :auto-resolve #(symbol (str "::" %))
   :readers      (fn [tag] #(tagged-literal tag %))
   :postprocess  located})

(defn ^{:stratum 1} clojure-path?
  "True when PATH names Clojure source or data, by its extension."
  [path]
  (contains? clojure-extensions (last (str/split (str path) #"\."))))

(defn- ^{:stratum 1} top-level [form]
  (if (reader-conditional? form) (mapcat top-level (branches form)) [form]))

(defn- ^{:stratum 1} walked? [form]
  (and (or (coll? form) (reader-conditional? form) (tagged-literal? form))
       (not (and (seq? form) (contains? skipped-heads (first form))))))

(defn ^{:stratum 1} test-names
  "The names of the `deftest` forms among FORMS, a file's top-level forms."
  [forms]
  (set (for [[head bound] (keep definition forms) :when (= "deftest" (name head))] (name bound))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-forms
  "TEXT's top-level forms as `read-opts` reads them, a top-level reader
   conditional giving each of its branches; nil when TEXT does not read as
   Clojure."
  [text]
  (try+
    (doall (mapcat top-level (edamame/parse-string-all (str text) read-opts)))
    ;; edamame refuses syntax with an ex-info, whose data `try+` matches
    ;; (`map?`); text the JVM refuses, such as a bad regex, throws an
    ;; Exception. Either way TEXT does not read.
    (catch map? _ nil)
    (catch Exception _ nil)))

(defn ^{:stratum 2} uses
  "Each place, `{:row :col :end-row :end-col}`, where FORMS' live code uses
   CITED, a symbol: a symbol of its name, and of its namespace or alias when
   it has one, or the keyword it names. A rich comment block, a namespace's
   requires, a `declare` and any definition of CITED's name hold no use, so
   neither its binding nor a call to itself counts."
  [forms cited]
  (for [form  forms
        :when (not= (name cited) (some-> (definition form) second name))
        sym   (tree-seq walked? elements form)
        :when (and (symbol? sym) (:row (meta sym)) (same-name? sym cited))]
    (meta sym)))

;; Rich comment
(comment
  (test-names (read-forms "(deftest a) ;; (deftest b)"))   ; => #{"a"}
  (uses (read-forms "(f x) (comment (f y))") 'f)          ; => ({:row 1 :col 2 :end-row 1 :end-col 3})
  (read-forms "(f"))  ; => nil
