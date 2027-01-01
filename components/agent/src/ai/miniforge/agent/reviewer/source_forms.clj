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
  "Reads Clojure source as forms, so a comment, a string, a `#_` form, a
   quote or a rich comment block never counts as code: the tests a file
   defines, and where its live code uses a name."
  (:require [ai.miniforge.agent.reviewer.source-bindings :as bindings]
            [ai.miniforge.agent.reviewer.source-platforms :as platforms]
            [ai.miniforge.agent.reviewer.source-prefixes :as prefixes]
            [ai.miniforge.agent.reviewer.source-scope :as scope]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private clojure-extensions
  "Extensions of the files read as Clojure forms; any other file is read as
   text."
  #{"bb" "clj" "cljc" "cljd" "cljs" "edn"})

(def ^{:stratum 0} ^:private skipped-heads
  "Heads of forms whose code no production run runs: a namespace's
   requires, a forward declaration, a rich comment block, a generated
   class's methods, a test."
  #{"comment" "declare" "deftest" "gen-class" "gen-interface" "ns"})

(def ^{:stratum 0} ^:private let-heads
  "Heads of forms that bind locals in a binding vector."
  #{"let" "let*" "loop" "loop*" "when-let" "if-let" "when-some" "if-some" "when-first" "for" "doseq" "dotimes" "with-open" "with-local-vars"})

(def ^{:stratum 0} ^:private fn-heads
  "Heads of forms that bind locals in parameter vectors."
  #{"fn" "fn*" "defn" "defn-" "defmacro"})

(def ^{:stratum 0} ^:private local-heads
  "Heads of forms that bind one local after a value."
  #{"catch" "as->"})

(def ^{:stratum 0} ^:private type-heads
  "Heads of forms whose method bodies bind their parameters but not their
   method's name."
  #{"reify" "defrecord" "deftype" "defprotocol" "definterface" "extend-type" "extend-protocol" "proxy"})

(def ^{:stratum 0} ^:private extend-heads
  "Heads of calls that install protocol methods from maps of method keyword to fn."
  #{"extend"})

(def ^{:stratum 0} definition-heads
  "The core heads whose form defines the name after the head. Inside another
   form, a call whose head starts with def, as `(default-opts x)`, defines nothing."
  #{"def" "defn" "defn-" "defmacro" "defonce" "defmulti" "defmethod" "defprotocol" "defrecord" "deftype" "definterface" "definline" "defstruct"})

(defn- ^{:stratum 0} located [{:keys [obj loc]}]
  (cond
    (symbol? obj)  (with-meta obj loc)
    (keyword? obj) (with-meta (symbol (str obj)) loc)
    :else          obj))

(defn- ^{:stratum 0} unresolved [alias]
  (symbol (str "::" alias)))

(defn- ^{:stratum 0} keyword-of [form]
  (if (and (symbol? form) (str/starts-with? (str form) ":")) (keyword (subs (str form) 1)) form))

(defn ^{:stratum 0} definition
  "`[head bound]` symbols when FORM is a definition, `(defn f ...)` or any
   other list whose head names a `def` form and whose second element is a
   symbol; nil otherwise."
  [form]
  (when (and (seq? form) (symbol? (first form)) (symbol? (second form)))
    (when (str/starts-with? (name (first form)) "def") [(first form) (second form)])))

(defn ^{:stratum 0} core-form?
  "True when FORM is a list whose head names one of HEADS, bare or qualified
   with `clojure.core` or `cljs.core`."
  [heads form]
  (let [head (when (seq? form) (first form))]
    (and (symbol? head) (contains? heads (name head)) (contains? #{nil "clojure.core" "cljs.core"} (namespace head)))))

(defn- ^{:stratum 0} quoted? [form]
  (and (seq? form) (= 'quote (first form))))

(defn- ^{:stratum 0} letfn-walks [local mode [_ specs & body]]
  (let [specs (filter seq? specs)
        inner (scope/scoped local mode (mapv first specs))]
    (concat (mapcat #(scope/fn-walks local inner (cons 'fn %)) specs) (scope/walks inner body))))

(defn- ^{:stratum 0} method-walks [local mode [_ multi dispatch & tail]]
  (concat (scope/walks mode [multi dispatch]) (scope/fn-walks local mode (cons 'fn tail))))

(defn- ^{:stratum 0} type-walks [local mode [head & parts]]
  (let [fields (when (contains? #{"defrecord" "deftype"} (name head)) (second parts))
        inner  (scope/scoped local mode [fields])]
    (mapcat #(if (scope/method-spec? %) (scope/fn-walks local inner (cons 'fn (rest %))) (scope/walks inner [%])) parts)))

(defn- ^{:stratum 0} method-bodies [parts]
  (mapcat #(if (scope/method-spec? %) (rest %) [%]) parts))

(defn- ^{:stratum 0} same-name? [sym cited]
  (and (= (name sym) (name cited))
       (= (bindings/keyword-symbol? sym) (bindings/keyword-symbol? cited))
       (or (nil? (namespace cited)) (= (namespace sym) (namespace cited)))))

(defn- ^{:stratum 0} live? [mode sym]
  (or (= :code mode) (bindings/keyword-symbol? sym) (and (= :shadowed mode) (some? (namespace sym))) (and (map? mode) (not (:quoted? mode)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private read-opts
  "edamame options that read any Clojure source: every syntax, reader
   conditionals kept, each `#_` kept as `platforms/discarded` marks it and
   each quote, syntax-quote, unquote, `#'`, `@` and tag as
   `platforms/prefixed` does, tagged literals and `::` aliases unresolved,
   and each symbol given its place as `{:row :col :end-row :end-col}`
   metadata. A keyword reads as the symbol of its text, `:a/b` as `:a/b`,
   so it has a place too. A syntax-quote stays unexpanded, as
   `(syntax-quote FORM)`, so its template is code."
  (merge (update-vals prefixes/heads (fn [head] (platforms/prefixed #(list head %))))
         {:all          true
          :read-cond    :preserve
          :uneval       platforms/discarded
          :auto-resolve unresolved
          :readers      (fn [tag] (platforms/prefixed #(tagged-literal tag %)))
          :postprocess  located}))

(defn ^{:stratum 1} clojure-path?
  "True when PATH names Clojure source or data, by its extension."
  [path]
  (contains? clojure-extensions (last (str/split (str path) #"\."))))

(defn ^{:stratum 1} defined-methods
  "`[head method]` symbols for each method FORM names when it defines, reifies, proxies or extends a type or protocol,
   `extend`'s method maps included."
  [form]
  (cond
    (core-form? type-heads form)   (for [part (rest form) :when (scope/method-spec? part)] [(first form) (first part)])
    (core-form? extend-heads form) (for [methods (take-nth 2 (drop 3 form)) :when (map? methods) method (keys methods) :let [key (keyword-of method)] :when (keyword? key)] [(first form) (symbol (name key))])))

(defn ^{:stratum 1} test-names
  "The names of the `deftest` forms among FORMS, a file's top-level forms."
  [forms]
  (set (for [[head bound] (keep definition forms) :when (= "deftest" (name head))] (name bound))))

(defn- ^{:stratum 1} aliases
  "How FORMS' `ns` form resolves `::` keywords: `:current` to its namespace
   and each alias to the namespace it names. An `ns` form the parser refuses
   names no alias."
  [forms]
  (let [ns-form (first (filter #(core-form? #{"ns"} %) forms))]
    (assoc (try+ (:aliases (edamame/parse-ns-form (walk/postwalk keyword-of ns-form)))
                 (catch Exception _ {}))
           :current (second ns-form))))

(defn- ^{:stratum 1} children [local mode form]
  (cond
    (tagged-literal? form)                                     (scope/walks mode [(:form form)])
    (not (seq? form))                                          (when (coll? form) (scope/walks mode form))
    (= :data mode)                                             (scope/walks :data form)
    (and (map? mode) (core-form? skipped-heads form))          (scope/walks (assoc mode :quoted? true) (rest form))
    (and (map? mode) (core-form? type-heads form) (definition form)) (scope/walks mode (method-bodies (drop 2 form)))
    (and (map? mode) (core-form? type-heads form))             (scope/walks mode (method-bodies (rest form)))
    (and (map? mode) (core-form? definition-heads form) (symbol? (second form))) (scope/walks mode (drop 2 form))
    (map? mode)                                                (prefixes/template-walks mode form)
    (core-form? #{"syntax-quote"} form)                        (scope/walks {:outer mode :depth 1} (rest form))
    (core-form? skipped-heads form)                            nil
    (quoted? form)                                             (scope/walks :data (rest form))
    (core-form? #{"defmethod"} form)                           (method-walks local mode form)
    (bindings/binds? local [(second (definition form))])       (children nil :shadowed form)
    (and (core-form? let-heads form) (vector? (second form)))  (scope/binding-walks local mode form)
    (core-form? fn-heads form)                                 (scope/fn-walks local mode form)
    (and (core-form? #{"letfn"} form) (vector? (second form))) (letfn-walks local mode form)
    (core-form? local-heads form)                              (scope/local-walks local mode form)
    (core-form? type-heads form)                               (type-walks local mode form)
    :else                                                      (scope/walks mode form)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-forms
  "TEXT's top-level forms as `read-opts` reads them, once for each platform
   its reader conditionals name, one platform's forms after another's. On
   each, `::k` reads in the namespace that platform's `ns` form names, and
   `::a/k` in the one its alias `a` names. Nil when TEXT does not read as
   Clojure."
  [text]
  (try+
    (let [parse   #(edamame/parse-string-all (str text) (assoc read-opts :auto-resolve %))
          kept    (parse unresolved)
          read-as (fn [platform] (let [names (aliases (platforms/platform-read platform kept))] (platforms/platform-read platform (parse #(or (get names %) (unresolved %))))))]
      (doall (mapcat read-as (platforms/platforms kept))))
    ;; edamame refuses syntax with an ex-info, whose data `try+` matches
    ;; (`map?`); text the JVM refuses, such as a bad regex, throws an
    ;; Exception. Either way TEXT does not read.
    (catch map? _ nil)
    (catch Exception _ nil)))

(defn ^{:stratum 2} uses
  "Each place, `{:row :col :end-row :end-col}`, where FORMS' live code uses
   CITED, a symbol: a symbol of its name, and of its namespace or alias when
   it has one, or the keyword it names. A quote, and a form whose head is in
   `skipped-heads`, hold no symbol use. A syntax-quote's template is code no
   local hides a name in, though a quote or skipped form in it holds no
   symbol use and a definition or a type's method in it does not use its
   name; each unquote that leaves the template is code where the
   syntax-quote sits. A binding is no use, and in the scope of a local of an
   unqualified CITED's name, as in a definition of that name other than a
   `defmethod`, only a qualified symbol of it is."
  [forms cited]
  (let [local (when-not (or (namespace cited) (bindings/keyword-symbol? cited)) (name cited))]
    (loop [todo (apply list (scope/walks :code forms)) found []]
      (let [[mode form] (peek todo)
            use?        (and (symbol? form) (:row (meta form)) (same-name? form cited) (live? mode form))]
        (cond
          (empty? todo) (vec (distinct found))
          use?          (recur (pop todo) (conj found (meta form)))
          :else         (recur (into (pop todo) (reverse (children local mode form))) found))))))

;; Rich comment
(comment
  (test-names (read-forms "(deftest a) ;; (deftest b)"))   ; => #{"a"}
  (uses (read-forms "(f x) (comment (f y))") 'f)          ; => [{:row 1 :col 2 :end-row 1 :end-col 3}]
  (uses (read-forms "(let [f 1] (inc f))") 'f)            ; => []
  (read-forms "(f"))  ; => nil
