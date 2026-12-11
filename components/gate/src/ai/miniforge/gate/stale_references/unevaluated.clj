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
  "The forms a Clojure file never evaluates, `(comment ...)` forms and
   `#_` discarded forms, found by reading its forms in context
   (`form-spans`), and the file with each replaced by a stand-in
   (`evaluated-text`)."
  (:require [ai.miniforge.gate.stale-references.lexical :as lexical]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} comment-heads
  "The heads of a rich comment by context: at top level, `comment` or
   `clojure.core/comment`; nested in code, where a local may shadow
   `comment`, only the qualified one."
  {:top #{"comment" "clojure.core/comment"} :code #{"clojure.core/comment"}})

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

(defn ^{:stratum 0} form-contexts
  "The context each form a head of KIND holds (`lexical/forms-read`) is
   read in, the head being in context CTX: in quoted data, quoted; after
   a quote or a tag, and for metadata, quoted; for the collection of a
   dispatch (`#(`, `#{`, `#?(`) and the target of metadata, code that is
   not itself a rich comment (:fixed); else code."
  [kind ctx]
  (take (get lexical/forms-read kind 0)
        (if (= :quoted ctx)
          (repeat :quoted)
          (get {:quote [:quoted] :tag [:quoted] :dispatch [:fixed] :meta [:quoted :fixed]} kind (repeat :code)))))

(defn ^{:stratum 0} child-context
  "The context of the elements of a collection in context CTX headed by
   HEAD (`list-head`): quoted in quoted data or a quote form (headed by
   `quote` or `clojure.core/quote`), else code."
  [ctx head]
  (if (or (= :quoted ctx) (contains? #{"quote" "clojure.core/quote"} head)) :quoted :code))

(defn ^{:stratum 0} read-forms
  "[end spans] once READ-FORM ([masked i ctx] -> [end spans]) has read
   the forms of MASKED from index I, each in the next context of CTXS:
   up to the last context; with CLOSE :close, up to a closing delimiter
   or the end, END then past it; with CLOSE :top, to the end, past any
   closing delimiter no form opened."
  [read-form masked i ctxs close]
  (loop [pos i, ctxs ctxs, spans []]
    (let [[start kind] (lexical/form-head masked pos)]
      (cond
        (and kind (seq ctxs))
        (let [[end found] (read-form masked pos (first ctxs))]
          (recur end (rest ctxs) (into spans found)))

        (and (= :top close) (< start (count masked)))
        (recur (inc start) ctxs spans)

        close
        [(min (inc start) (count masked)) spans]

        :else
        [pos spans]))))

(defn ^{:stratum 0} stack-overflow?
  "Whether E, a thrown value, is a StackOverflowError, matched by class
   name: Babashka 1.12.215, the minimum version, cannot resolve the class."
  [e]
  (= "java.lang.StackOverflowError" (.getName (class e))))

(defn ^{:stratum 0} stand-in
  "What replaces S, the text at offset START of a span of KIND, keeping
   its length and line breaks so every offset holds (`subs` counts UTF-16
   chars): spaces for a discarded form, which reads as nothing; for a rich
   comment, START between spaces in the first blanked run that fits it
   (spaces where none does, possible only past offset 99,999), so it
   reads as one form apart from its neighbors, distinct from any other."
  [s kind start]
  (let [blank (str/escape s #(when-not (#{\return \newline} %) \space))
        n     (str " " start " ")]
    (if (= :comment kind) (str/replace-first blank (str/replace n #"." " ") n) blank)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} form-spans
  "[end spans]: where the form at index I of MASKED (`lexical/form-head`)
   ends, read in context CTX (:top, at top level, or :code; :quoted, for
   data; :fixed, for code that is not itself a rich comment), and the
   spans [start end kind] in it of what the reader never evaluates, in
   order: `#_` with the form it discards (:discard), in data too, and a
   list headed by a rich comment's head in CTX (`comment-heads`) (:comment)."
  [masked i ctx]
  (let [[start kind after] (lexical/form-head masked i)
        head               (list-head masked start)]
    (cond
      (= :discard kind)
      (let [gone        (lexical/form-end masked after)
            [end spans] (form-spans masked gone ctx)]
        [end (into [[start gone :discard]] spans)])

      (contains? (get comment-heads ctx) head)
      (let [end (lexical/form-end masked start)]
        [end [[start end :comment]]])

      (= :collection kind)
      (read-forms form-spans masked after (repeat (child-context ctx head)) :close)

      :else
      (read-forms form-spans masked after (form-contexts kind ctx) nil))))

(defn ^{:stratum 1} blank-spans
  "TEXT with each [start end kind] of SPANS (in order, none overlapping)
   replaced by its `stand-in`, and the text between them unchanged, in
   one pass."
  [text spans]
  (let [cuts (partition 2 1 (concat [0] (mapcat #(take 2 %) spans) [(count text)]))
        kept (map #(apply subs text %) (take-nth 2 cuts))
        gone (map (fn [[start end kind]] (stand-in (subs text start end) kind start)) spans)]
    (apply str (interleave kept (concat gone [""])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} evaluated-text
  "CONTENT as the reader evaluates it: each form it never evaluates
   (`form-spans`, bounded in `lexical/masked-text` so no string, comment
   or character literal moves a bound) replaced by its `stand-in`
   (`blank-spans`). All of CONTENT is unchanged where its forms nest
   deeper than the stack can read: the gate reads every changed file,
   Clojure or not, and an Error would escape it."
  [content]
  (let [text (str content)]
    (try+
      (blank-spans text (second (read-forms form-spans (lexical/masked-text text) 0 (repeat :top) :top)))
      (catch stack-overflow? _ text))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A rich comment reads as its offset, a discarded form as nothing
  (evaluated-text "(def a 1)\n(comment :x)\n#_ :gone/key (def b 1)")
  ;; => "(def a 1)\n 10         \n             (def b 1)"

  ;; Quoted data keeps its comment lists; `#_` discards in data too
  (evaluated-text "'[(comment :x) #_ :y]")
  ;; => "'[(comment :x)      ]"

  :leave-this-here)
