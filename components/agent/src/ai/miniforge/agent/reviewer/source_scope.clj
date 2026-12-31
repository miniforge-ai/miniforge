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
(ns ai.miniforge.agent.reviewer.source-scope
  "How a form that binds locals reads: which of its parts are bindings, read
   as data, which are code, and where a local hides a cited name.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} walks
  "Each of FORMS paired with MODE: `:code`, where a symbol is a use, or
   `:data`, where only a keyword is."
  [mode forms]
  (map #(vector mode %) forms))

(defn ^{:stratum 0} shadows?
  "True when PATTERN binds a local named LOCAL; a keyword in PATTERN binds
   none. LOCAL is nil for a name no local can hide: a keyword or a qualified
   symbol."
  [local pattern]
  (boolean (and local (some #(and (symbol? %) (= local (name %)) (not= \: (first (str %)))) (tree-seq coll? seq pattern)))))

(defn- ^{:stratum 0} arity? [form]
  (or (vector? form) (and (seq? form) (vector? (first form)))))

(defn- ^{:stratum 0} pairs [bindings]
  (mapcat (fn [[pattern init :as pair]] (if (and (= ":let" (str pattern)) (vector? init)) (pairs init) [pair]))
          (partition-all 2 bindings)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} method-spec?
  "True when FORM is `(name [params] ...)` or `(name ([params] ...) ...)`."
  [form]
  (and (seq? form) (symbol? (first form)) (arity? (second form))))

(defn- ^{:stratum 1} arity-walks [local [params & body]]
  (concat (walks :data [params]) (when-not (shadows? local params) (walks :code body))))

(defn ^{:stratum 1} local-walks
  "How `(head value local & body)`, a `catch` or `as->`, reads: VALUE is code,
   LOCAL a binding, and BODY code unless LOCAL hides the name."
  [local [_ value bound & body]]
  (concat (walks :code [value]) (walks :data [bound]) (when-not (shadows? local [bound]) (walks :code body))))

(defn ^{:stratum 1} binding-walks
  "How a `let`-like form reads: each pattern is a binding; each init is code
   up to and including the first pattern that binds LOCAL; the body is code
   unless a pattern bound LOCAL."
  [local [_ bindings & body]]
  (let [all          (pairs bindings)
        [free bound] (split-with #(not (shadows? local (first %))) all)]
    (concat (walks :data (map first all))
            (walks :code (map second (concat free (take 1 bound))))
            (when (empty? bound) (walks :code body)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fn-walks
  "How a `fn`-like form reads: its name and parameters are bindings and the
   rest code, but an arity's body is code only when its parameters do not
   bind LOCAL, and a name that binds LOCAL hides it in the whole form."
  [local [_ & more]]
  (let [[named more]  (if (symbol? (first more)) [(first more) (rest more)] [nil more])
        [pre arities] (split-with (complement arity?) more)
        arity-forms   (if (vector? (first arities)) [arities] arities)]
    (when-not (shadows? local [named])
      (concat (walks :data [named])
              (walks :code pre)
              (mapcat #(if (arity? %) (arity-walks local %) (walks :code [%])) arity-forms)))))

;; Rich comment
(comment
  (binding-walks "x" '(let [y (f x) x 1 z (g x)] x))  ; => ([:data y] [:data x] [:data z] [:code (f x)] [:code 1])
  (fn-walks "x" '(fn [x] (f x))))  ; => ([:data nil] [:data [x]])
