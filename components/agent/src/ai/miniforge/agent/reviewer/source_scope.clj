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
   as data, which are code, and where a local hides a cited name."
  (:require [ai.miniforge.agent.reviewer.source-bindings :as bindings]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} walks
  "Each of FORMS paired with MODE: `:code`, where a symbol is a use;
   `:shadowed`, code where a local hides the cited name, so only a
   qualified symbol is; `:data`, where only a keyword is; or a map, code in
   a syntax-quote's template."
  [mode forms]
  (map #(vector mode %) forms))

(defn ^{:stratum 0} scoped
  "The mode of code in PATTERN's scope: `:shadowed` when PATTERN binds a
   local named LOCAL, MODE otherwise."
  [local mode pattern]
  (if (bindings/binds? local pattern) :shadowed mode))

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

(defn ^{:stratum 1} binding-walks
  "How a `let`-like form reads in MODE: each pattern is a binding; each init
   up to and including the first pattern that binds LOCAL is code in MODE;
   later inits and the body are shadowed code when a pattern bound LOCAL."
  [local mode [_ bindings & body]]
  (let [all          (pairs bindings)
        [free bound] (split-with #(not (bindings/binds? local (first %))) all)
        inner        (if (seq bound) :shadowed mode)]
    (concat (walks :data (map first all))
            (walks mode (map second (concat free (take 1 bound))))
            (walks inner (concat (map second (rest bound)) body)))))

(defn- ^{:stratum 1} arity-walks [local mode [params & body]]
  (concat (walks :data [params]) (walks (scoped local mode params) body)))

(defn ^{:stratum 1} local-walks
  "How `(head value local & body)`, a `catch` or `as->`, reads in MODE:
   VALUE is code, LOCAL a binding, and BODY code in LOCAL's scope."
  [local mode [_ value bound & body]]
  (concat (walks mode [value]) (walks :data [bound]) (walks (scoped local mode [bound]) body)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fn-walks
  "How a `fn`-like form reads in MODE: its name and parameters are bindings
   and the rest code in its name's scope, an arity's body also in the scope
   of its parameters."
  [local mode [_ & more]]
  (let [[named more]  (if (symbol? (first more)) [(first more) (rest more)] [nil more])
        [pre arities] (split-with (complement arity?) more)
        arity-forms   (if (vector? (first arities)) [arities] arities)
        inner         (scoped local mode [named])]
    (concat (walks :data [named])
            (walks inner pre)
            (mapcat #(if (arity? %) (arity-walks local inner %) (walks inner [%])) arity-forms))))

;; Rich comment
(comment
  (binding-walks "x" :code '(let [y (f x) x 1 z (g x)] x))  ; => (... [:code (f x)] [:code 1] [:shadowed (g x)] [:shadowed x])
  (fn-walks "x" :code '(fn [x] (f x))))  ; => ([:data nil] [:data [x]] [:shadowed (f x)])
