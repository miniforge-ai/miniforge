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
(ns ai.miniforge.gate.stale-references.unevaluated
  "The forms a Clojure file never evaluates, top-level `(comment ...)`
   forms and `#_` discarded forms, found by reading its forms
   (`form-spans`), and the file with each blanked (`evaluated-text`)."
  (:require [ai.miniforge.gate.stale-references.lexical :as lexical]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} comment-heads
  "The heads of a rich comment, read at top level only: there the reader
   evaluates every form, while whether a nested list is evaluated rests
   on the forms around it (a quote, `case`, a local named `comment`, a
   reader conditional, any macro), which the text does not settle."
  #{"comment" "clojure.core/comment"})

(defn ^{:stratum 0} list-head
  "The token heading the list whose `(` is at index I of MASKED
   (`lexical/masked-text`), as the reader reads it: past any form
   discarded (`#_`) and any metadata (`^`) before it. Nil when no list
   starts at I, or no token heads it."
  [masked i]
  (when (= \( (get masked i))
    (loop [pos (inc i)]
      (let [[start kind after] (lexical/form-head masked pos)]
        (case kind
          (:discard :meta) (recur (lexical/form-end masked after))
          :token   (subs masked start after)
          nil)))))

(defn ^{:stratum 0} read-forms
  "[end spans] once READ-FORM ([masked i top?] -> [end spans]) has read
   forms of MASKED from index I, at top level when TOP?: N of them, or
   every one when N is nil; with CLOSE :close, up to a closing delimiter
   or the end, END then past it; with CLOSE :top, to the end, past any
   closing delimiter no form opened."
  [read-form masked i n top? close]
  (loop [pos i, n n, spans []]
    (let [[start kind] (lexical/form-head masked pos)]
      (cond
        (and kind (not= 0 n))
        (let [[end found] (read-form masked pos top?)]
          (recur end (some-> n dec) (into spans found)))

        (and (= :top close) (< start (count masked)))
        (recur (inc start) n spans)

        close
        [(min (inc start) (count masked)) spans]

        :else
        [pos spans]))))

(defn ^{:stratum 0} stack-overflow?
  "Whether E, a thrown value, is a StackOverflowError, matched by class
   name: Babashka 1.12.215, the minimum version, cannot resolve the class."
  [e]
  (= "java.lang.StackOverflowError" (.getName (class e))))

(defn ^{:stratum 0} blanked
  "S with a space for each char but a line break, so every offset holds
   (`subs` counts UTF-16 chars) and the reader reads nothing there."
  [s]
  (str/escape s #(when-not (#{\return \newline} %) \space)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} form-spans
  "[end spans]: where the form at index I of MASKED (`lexical/form-head`)
   ends, and the spans [start end] in it of what the reader never
   evaluates, in order: `#_` with the form it discards, at any depth, a
   run of them in a loop so its length costs no stack, and, when TOP?, a
   list headed by a rich comment's head (`comment-heads`)."
  [masked i top?]
  (let [[start kind after] (lexical/form-head masked i)]
    (cond
      (= :discard kind)
      (loop [pos start, spans []]
        (let [[from head past] (lexical/form-head masked pos)]
          (if (= :discard head)
            (let [gone (lexical/form-end masked past)] (recur gone (conj spans [from gone])))
            (let [[end found] (form-spans masked pos top?)] [end (into spans found)]))))

      (and top? (contains? comment-heads (list-head masked start)))
      (let [end (lexical/form-end masked start)]
        [end [[start end]]])

      (= :collection kind)
      (read-forms form-spans masked after nil false :close)

      :else
      (read-forms form-spans masked after (get lexical/forms-read kind 0) false nil))))

(defn ^{:stratum 1} blank-spans
  "TEXT with each [start end] of SPANS (in order, none overlapping)
   `blanked`, and the text between them unchanged, in one pass."
  [text spans]
  (let [cuts (partition 2 1 (concat [0] (apply concat spans) [(count text)]))
        kept (map #(apply subs text %) (take-nth 2 cuts))
        gone (map (fn [[start end]] (blanked (subs text start end))) spans)]
    (apply str (interleave kept (concat gone [""])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} evaluated-text
  "CONTENT as the reader evaluates it: each form it never evaluates
   (`form-spans`, bounded in `lexical/masked-text` so no string, comment
   or character literal moves a bound) blanked (`blank-spans`). All of
   CONTENT is unchanged where its forms nest deeper than the stack can
   read: the gate reads every changed file, Clojure or not, and an Error
   would escape it."
  [content]
  (let [text (str content)]
    (try+
      (blank-spans text (second (read-forms form-spans (lexical/masked-text text) 0 nil true :top)))
      (catch stack-overflow? _ text))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A top-level rich comment and a discarded form read as nothing
  (evaluated-text "(def a 1)\n(comment :x)\n#_ :gone/key (def b 1)")
  ;; => "(def a 1)\n            \n             (def b 1)"

  ;; A nested comment list is kept; `#_` discards at any depth
  (evaluated-text "(f (clojure.core/comment :x) #_ :y)")
  ;; => "(f (clojure.core/comment :x)      )"

  :leave-this-here)
