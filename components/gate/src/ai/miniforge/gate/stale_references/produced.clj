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
  (:require [ai.miniforge.gate.stale-references.platform :as platform]
            [ai.miniforge.gate.stale-references.positions :as positions]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} form-keywords
  "The keywords FORM produces, DATA? true when FORM is written as data:
   a keyword written, and the keys a fn form destructures."
  [data? form]
  (if (keyword? form)
    (when data? [form])
    (concat (positions/param-keywords-of form) (mapcat #(apply form-keywords %) (positions/children data? form)))))

(defn ^{:stratum 0} named-keywords
  "The keywords FORM names, read or written, on any platform: each keyword
   in it, and each key a map in it destructures (`{:keys [status]}`),
   whatever its position."
  [form]
  (let [nodes        (tree-seq platform/nested? platform/elements form)
        destructured (mapcat positions/entry-keys (mapcat seq (filter map? nodes)))]
    (filter keyword? (concat nodes destructured))))

(defn ^{:stratum 0} def-visibility
  "The name a def FORM gives, as a string, and whether the var is private,
   as [name private?]. Private: a `defn-`, `:private` metadata on the name
   (`^:private`, `^{:private true}`), or a `defn`, `defmacro` or `defmulti`
   attr map holding `:private true`, after an optional docstring. Nil for a
   form that is no `def`, `defn`, `defn-`, `defmacro` or `defmulti`, or
   whose name is no symbol."
  [form]
  (when (and (seq? form) (contains? '#{def defn defn- defmacro defmulti} (first form)) (symbol? (second form)))
    (let [[head def-name & more] form
          attrs    (when-not (= 'def head) (if (string? (first more)) (second more) (first more)))
          private? (or (= 'defn- head) (:private (meta def-name)) (and (map? attrs) (:private attrs)))]
      [(str def-name) (boolean private?)])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} private-names
  "The names FORMS def only privately (`def-visibility`), at any depth and
   in any reader-conditional branch. A name def'd publicly anywhere in
   FORMS, such as in another platform's branch or in quoted data, is left
   out: some reader may still refer to it."
  [forms]
  (let [defs   (keep def-visibility (tree-seq platform/nested? platform/elements forms))
        public (into #{} (comp (remove second) (map first)) defs)]
    (into #{} (comp (filter second) (map first) (remove public)) defs)))

(defn ^{:stratum 1} names
  "The keywords CONTENT names (`named-keywords`), as written and as each
   platform reads it (`platform/platform-forms`), so a `:keys` vector a
   reader conditional chooses or fills names its keys; none when edamame
   cannot read CONTENT."
  [content]
  (let [forms (platform/read-forms content)]
    (into #{} (comp (mapcat named-keywords) (map str)) (concat forms (platform/platform-forms forms)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} tokens
  "The tokens CONTENT produces: the def'd names among CANDIDATES (the
   keywords and def'd names found in it) but those it defs only privately
   (`private-names`), which no other file can refer to, and each keyword
   `form-keywords` finds in CONTENT as some platform reads it
   (`platform/platform-forms`), named in its text or not
   (`{:keys [status]}`), an auto-resolved one (`::k`), whose namespace
   the read leaves as `::` and its alias, aside. All of CANDIDATES when
   edamame cannot read CONTENT."
  [content candidates]
  (if-let [forms (platform/read-forms content)]
    (let [keywords (map str (mapcat #(form-keywords false %) (platform/platform-forms forms)))
          produced (remove #(str/starts-with? % "::") keywords)
          private  (private-names forms)]
      (into (set produced) (remove #(or (str/starts-with? % ":") (contains? private %))) candidates))
    candidates))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A branch's values in a map are written; a key passed to `get` is read
  (form-keywords false '(defn f [m ok?] {:status (if ok? :pending :done) :v (get m :k)}))
  ;; => (:status :pending :done :v)

  ;; Of the candidates, the def'd name and the written key
  (tokens "(defn f [m] {:status (:k m)})" #{":status" ":k" "f"})
  ;; => #{"f" ":status"}

  ;; A key the fn destructures by symbol, which no candidate names
  (tokens "(defn check [{:keys [status]}] status)" #{":keys" "check"})
  ;; => #{"check" ":status"}

  ;; A key destructured in a let is named, though not produced
  (names "(defn render [opts] (let [{:keys [class]} opts] class))")
  ;; => #{":keys" ":class"}

  ;; A private def's name is no other file's to refer to
  (tokens "(defn- helper [] 1)\n(defn run [] (helper))" #{"helper" "run"})
  ;; => #{"run"}

  ;; ... unless another platform's branch defs it publicly
  (tokens "#?(:clj (defn- helper [] 1) :cljs (defn helper [] 1))" #{"helper"})
  ;; => #{"helper"}

  ;; Unreadable content keeps every candidate
  (tokens "(defn f [m] {:status (:k m)" #{":status" ":k"})
  ;; => #{":k" ":status"}

  :leave-this-here)
