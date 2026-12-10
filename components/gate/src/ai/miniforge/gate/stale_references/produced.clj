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
   against those it only reads or passes to a function. A top-level
   `(comment ...)` form produces nothing: nothing evaluates it."
  (:require [ai.miniforge.gate.stale-references.platform :as platform]
            [ai.miniforge.gate.stale-references.positions :as positions]
            [clojure.set :as set]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} def-heads
  "The heads after which `stale-references/def-name-pattern` takes a
   def'd name."
  '#{def defn defn- defmacro defmulti})

(defn ^{:stratum 0} comment-form?
  "Whether FORM is a `(comment ...)` form, which the reader reads but
   nothing evaluates: its body is example code, not what the file
   produces."
  [form]
  (and (seq? form) (= 'comment (positions/core-name (first form)))))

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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} def-names
  "The names FORMS def at any depth, as strings: the symbol after a
   `def-heads` head."
  [forms]
  (set (for [form  (mapcat #(tree-seq platform/nested? platform/elements %) forms)
             :when (and (seq? form) (symbol? (second form)))
             :when (contains? def-heads (positions/core-name (first form)))]
         (str (second form)))))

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
   keywords and def'd names found in it), and each keyword
   `form-keywords` finds in CONTENT as some platform reads it
   (`platform/platform-forms`), named in its text or not
   (`{:keys [status]}`), an auto-resolved one (`::k`), whose namespace
   the read leaves as `::` and its alias, aside. A top-level
   `(comment ...)` form (`comment-form?`) adds neither its keywords nor a
   name only it defs. All of CANDIDATES when edamame cannot read CONTENT."
  [content candidates]
  (if-let [forms (platform/read-forms content)]
    (let [code         (remove comment-form? forms)
          example-defs (set/difference (def-names (filter comment-form? forms)) (def-names code))
          keywords     (map str (mapcat #(form-keywords false %) (platform/platform-forms code)))
          produced     (remove #(str/starts-with? % "::") keywords)]
      (into (set produced) (comp (remove #(str/starts-with? % ":")) (remove example-defs)) candidates))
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

  ;; Unreadable content keeps every candidate
  (tokens "(defn f [m] {:status (:k m)" #{":status" ":k"})
  ;; => #{":k" ":status"}

  ;; A rich comment's keywords and defs are examples, not produced
  (tokens "(def limits {:a 1})\n(comment (def sample {:b 2}))" #{":a" ":b" "limits" "sample"})
  ;; => #{":a" "limits"}

  :leave-this-here)
