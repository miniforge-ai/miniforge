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
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} row-offsets
  "The offset in CONTENT at which each row the reader counts starts, row 1
   first. A row ends at `\\n`, or at `\\r` with a `\\n` or `\\f` after
   it, which the reader reads as one line break. One pass over the line
   breaks, so a long last line without one costs no rescans."
  [content]
  (let [breaks (re-matcher #"\r[\n\f]?|\n" content)]
    (loop [offsets [0]]
      (if (.find breaks)
        (recur (conj offsets (.end breaks)))
        offsets))))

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

(defn ^{:stratum 1} code-outside-comments
  "CONTENT with each top-level `(comment ...)` form (`comment-form?`)
   blanked, every UTF-16 char but a line break a space (`str/escape`), by
   the span the reader records for it, which counts UTF-16 chars as
   `subs` does. One space per char keeps the length, so each later span
   still marks its form. So text such as a def a comment form holds,
   discarded (`#_`) or not, is gone, and the rest keeps its place.
   CONTENT itself when edamame cannot read it."
  [content]
  (let [rows   (row-offsets content)
        offset (fn [row col] (+ (nth rows (dec row)) (dec col)))
        spans  (for [form  (platform/read-forms content)
                     :when (comment-form? form)
                     :let  [{:keys [row col end-row end-col]} (meta form)]]
                 [(offset row col) (offset end-row end-col)])]
    (reduce (fn [text [start end]]
              (str (subs text 0 start) (str/escape (subs text start end) #(when-not (#{\return \newline} %) \space)) (subs text end)))
            content
            spans)))

(defn ^{:stratum 1} names
  "The keywords CONTENT names (`named-keywords`), as written and as each
   platform reads it (`platform/platform-forms`), so a `:keys` vector a
   reader conditional chooses or fills names its keys; none when edamame
   cannot read CONTENT."
  [content]
  (let [forms (platform/read-forms content)]
    (into #{} (comp (mapcat named-keywords) (map str)) (concat forms (platform/platform-forms forms)))))

(defn ^{:stratum 1} tokens
  "The tokens CONTENT produces: the def'd names among CANDIDATES (the
   keywords and def'd names found in its code outside its rich comments,
   `code-outside-comments`), and each keyword
   `form-keywords` finds in CONTENT as some platform reads it
   (`platform/platform-forms`), named in its text or not
   (`{:keys [status]}`), an auto-resolved one (`::k`), whose namespace
   the read leaves as `::` and its alias, aside. A top-level
   `(comment ...)` form (`comment-form?`) adds none of its keywords. All
   of CANDIDATES when edamame cannot read CONTENT."
  [content candidates]
  (if-let [forms (platform/read-forms content)]
    (let [keywords (map str (mapcat #(form-keywords false %) (platform/platform-forms (remove comment-form? forms))))
          produced (remove #(str/starts-with? % "::") keywords)]
      (into (set produced) (remove #(str/starts-with? % ":")) candidates))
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

  ;; A rich comment's keywords are examples, not produced
  (tokens "(def limits {:a 1})\n(comment {:b 2})" #{":a" ":b" "limits"})
  ;; => #{":a" "limits"}

  ;; Its defs, discarded or not, leave the code a def'd name is found in
  (code-outside-comments "(def limits 1)\n(comment #_(def sample 2))")
  ;; => "(def limits 1)\n                          "

  :leave-this-here)
