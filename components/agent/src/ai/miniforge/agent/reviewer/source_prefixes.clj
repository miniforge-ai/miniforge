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
(ns ai.miniforge.agent.reviewer.source-prefixes
  "Reader prefixes, such as `'` and `` ` ``, as the reviewer reads them: the
   head each builds its form with, and which parts of a syntax-quote's
   template are code."
  (:require [ai.miniforge.agent.reviewer.source-scope :as scope]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} heads
  "The head of the form each reader prefix builds, by prefix. A syntax-quote
   stays unexpanded, so its template is read as written."
  {:quote 'quote :syntax-quote 'syntax-quote :unquote 'clojure.core/unquote :unquote-splicing 'clojure.core/unquote-splicing :var 'var :deref 'clojure.core/deref})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} template-walks
  "Each part of FORM, in a syntax-quote's template, paired with the mode it
   reads in. MODE is the template's: `{:outer :depth :quoted?}`, where
   :outer is the mode the outermost syntax-quote sits in, :depth the
   syntax-quotes an unquote must leave, and :quoted? true inside a quote. A
   syntax-quote adds a level and an unquote removes one; an unquote that
   leaves the last is code in :outer."
  [{:keys [outer depth] :as mode} form]
  (let [head     (when (seq? form) (first form))
        unquote? (contains? #{(:unquote heads) (:unquote-splicing heads)} head)]
    (cond
      (= (:syntax-quote heads) head) (scope/walks (update mode :depth inc) (rest form))
      (and unquote? (= 1 depth))     (scope/walks outer (rest form))
      unquote?                       (scope/walks (update mode :depth dec) (rest form))
      (= (:quote heads) head)        (scope/walks (assoc mode :quoted? true) (rest form))
      (coll? form)                   (scope/walks mode form))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} unquoted
  "The forms a syntax-quote FORM evaluates as it builds its template: each
   unquote and unquote-splicing operand of FORM's own template, not of a
   syntax-quote the template nests."
  [form]
  (loop [todo (list [{:outer ::evaluated :depth 1} (second form)]) found []]
    (let [[mode child] (peek todo)]
      (cond
        (empty? todo)        found
        (= ::evaluated mode) (recur (pop todo) (conj found child))
        :else                (recur (into (pop todo) (template-walks mode child)) found)))))

;; Rich comment
(comment
  (unquoted '(syntax-quote (a (clojure.core/unquote b)))))  ; => [b]
