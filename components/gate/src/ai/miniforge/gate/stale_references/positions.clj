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
(ns ai.miniforge.gate.stale-references.positions
  "Where the sub-forms of a read Clojure form stand: `children` marks each
   written (as data, so a keyword there is produced) or read, and
   `param-keywords-of` gives the keys a fn form destructures."
  (:require [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} key-writers
  "Functions that write into a map: in a call that is or passes one
   (`(assoc m :k v)`, `(swap! a assoc :k v)`), each form from that
   function on is written."
  #{'assoc 'assoc-in 'update 'update-in})

(def ^{:stratum 0} fn-heads
  "Forms whose parameter vectors are an API, each with the number of its
   leading elements (the head, a name, a dispatch value) before them."
  {'defn      2
   'defn-     2
   'defmacro  2
   'fn        1
   'defmethod 3})

(def ^{:stratum 0} branch-reads
  "Forms whose value is one of their own arguments, each with how many
   leading arguments are read: a test, a binding vector, a `case` or
   `condp` expression."
  {'if        1
   'if-not    1
   'when      1
   'when-not  1
   'if-let    1
   'when-let  1
   'if-some   1
   'when-some 1
   'let       1
   'loop      1
   'binding   1
   'do        0
   'or        0
   'and       0
   'cond      0
   'case      1
   'condp     2})

(def ^{:stratum 0} clause-heads
  "Branch forms whose arguments after the read ones are test/value
   clause pairs."
  #{'cond 'case 'condp})

(defn ^{:stratum 0} core-name
  "X's name when X is a symbol that is unqualified or in clojure.core,
   else nil."
  [x]
  (when (and (symbol? x) (contains? #{nil "clojure.core"} (namespace x)))
    (symbol (name x))))

(defn ^{:stratum 0} binding-entry?
  "Whether map entry [K V] is destructuring: a binding form for a key
   (`{x :k}`), a `:keys`, `:strs` or `:syms` vector, `:as` a symbol, or
   `:or` a map of defaults."
  [[k v]]
  (or (symbol? k) (map? k) (vector? k)
      (and (keyword? k) (contains? #{"keys" "strs" "syms"} (name k)) (vector? v))
      (and (= :as k) (symbol? v))
      (and (= :or k) (map? v) (every? symbol? (keys v)))))

(defn ^{:stratum 0} entry-keys
  "The keys destructuring map entry [K V] names: V for a binding form K,
   and for a `:keys` vector K each keyword or symbol in it, a symbol taken
   in its own namespace or K's. None for another directive."
  [[k v]]
  (cond
    (not (keyword? k))                    [v]
    (and (= "keys" (name k)) (vector? v)) (for [x v :when (ident? x)] (keyword (or (namespace x) (namespace k)) (name x)))
    :else                                 nil))

(defn ^{:stratum 0} clause-split
  "ARGS as test/value clause pairs: [tests values], an unpaired last
   argument being a default value. With TERNARY? (`condp`), a
   `test :>> f` clause is read whole."
  [ternary? args]
  (loop [args args tests [] values []]
    (cond
      (and ternary? (= :>> (second args))) (recur (drop 3 args) (into tests (take 3 args)) values)
      (next args)                          (recur (drop 2 args) (conj tests (first args)) (conj values (second args)))
      :else                                [tests (into values args)])))

(defn ^{:stratum 0} reader-branches
  "The branch forms of reader conditional RC, without their feature
   keywords."
  [rc]
  (take-nth 2 (rest (:form rc))))

(defn ^{:stratum 0} fn-arities
  "The arities `([params] body...)` of a fn form whose TAIL follows its
   head, name or dispatch value: its one arity, or each listed. A name,
   docstring or attr map before them is metadata, in none."
  [tail]
  (let [tail (drop-while (complement (some-fn vector? seq?)) tail)]
    (if (vector? (first tail)) [tail] (filter seq? tail))))

(defn ^{:stratum 0} arity-forms
  "The forms of fn arity [PARAMS & BODY]: a condition map that leads a
   longer body (`{:pre [...] :post [...]}`) gives its conditions, not
   its keys."
  [[params & body]]
  (if (and (map? (first body)) (next body))
    (concat [params] (vals (first body)) (rest body))
    (cons params body)))

(defn ^{:stratum 0} marked
  "FORMS, each paired with WRITTEN?."
  [written? forms]
  (map #(vector written? %) forms))

(defn ^{:stratum 0} literal
  "Quoted FORM as the data it is: each list in it a vector, so none reads
   as a call."
  [form]
  (walk/prewalk #(if (seq? %) (vec %) %) form))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} param-keywords
  "The keywords parameter FORM destructures as keys, at any depth: `:k`
   in `{x :k}`, and `:k` or `k` in a `:keys` vector."
  [form]
  (cond
    (vector? form)             (mapcat param-keywords form)
    (map? form)                (filter keyword? (concat (mapcat entry-keys form) (mapcat param-keywords (keys form))))
    (reader-conditional? form) (mapcat param-keywords (reader-branches form))
    :else                      nil))

(defn ^{:stratum 1} branch-split
  "[read value] arguments of a form headed by HEAD whose value is one of
   its own ARGS (`branch-reads`), or nil for any other head."
  [head args]
  (when-let [reads (get branch-reads head)]
    (let [[lead more] (split-at reads args)
          [tests values] (if (clause-heads head) (clause-split (= 'condp head) more) [nil more])]
      [(concat lead tests) values])))

(defn ^{:stratum 1} call-children
  "The marked sub-forms of call FORM: those from a key writer on written,
   the rest read."
  [form]
  (let [[call writes] (split-with #(not (key-writers (core-name %))) form)]
    (concat (marked false call) (marked true writes))))

(defn ^{:stratum 1} fn-children
  "The marked sub-forms of a fn form headed by HEAD: a `defmethod`
   dispatch value written, and each arity's forms (`arity-forms`) read."
  [head form]
  (let [dispatch (when (= 'defmethod head) [[true (nth form 2 nil)]])
        arities  (fn-arities (drop (fn-heads head) form))]
    (concat dispatch (marked false (mapcat arity-forms arities)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} param-keywords-of
  "The keys fn FORM destructures from its arguments, or nil when FORM is
   not a fn form."
  [form]
  (when-let [lead (and (seq? form) (get fn-heads (core-name (first form))))]
    (mapcat param-keywords (map first (fn-arities (drop lead form))))))

(defn ^{:stratum 2} children
  "FORM's sub-forms, each paired with whether it is written, DATA? true
   when FORM is: a map literal's keys and values are written unless it
   destructures, quoted data, a tagged literal's payload and a branch's
   values keep DATA? (its tests are read), and a `def` value or key
   writer argument is written."
  [data? form]
  (let [head     (when (seq? form) (core-name (first form)))
        branches (when head (branch-split head (rest form)))]
    (cond
      (reader-conditional? form)      (marked data? (reader-branches form))
      (tagged-literal? form)          [[data? (:form form)]]
      (map? form)                     (when (or data? (not-any? binding-entry? form)) (marked true (apply concat form)))
      (or (vector? form) (set? form)) (marked data? form)
      (not (seq? form))               nil
      (= 'ns head)                    nil
      (= 'quote head)                 [[data? (literal (second form))]]
      (#{'def 'defonce} head)         (marked true (drop 2 form))
      (fn-heads head)                 (fn-children head form)
      branches                        (concat (marked false (first branches)) (marked data? (second branches)))
      :else                           (call-children form))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A key writer's arguments are written; a call among them reads its own
  (children false '(assoc m :status (get m :k)))
  ;; => ([true assoc] [true m] [true :status] [true (get m :k)])

  ;; The keys a fn destructures
  (param-keywords-of '(defn f [{:keys [id] n :name}] n))
  ;; => (:id :name)

  :leave-this-here)
