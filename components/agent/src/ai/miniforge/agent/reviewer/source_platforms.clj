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
(ns ai.miniforge.agent.reviewer.source-platforms
  "How source read with its reader conditionals kept reads on each platform
   they name, so a name, a parameter vector, a method or an `ns` alias a
   conditional holds is where that platform's reader puts it.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} features [form]
  (cond
    (reader-conditional? form) (concat (map str (take-nth 2 (:form form))) (mapcat features (:form form)))
    (coll? form)               (mapcat features form)))

(defn- ^{:stratum 0} chosen [feature conditional]
  (take 1 (for [[key value] (partition 2 (:form conditional)) :when (contains? (hash-set feature ":default") (str key))] value)))

(def ^{:stratum 0} ^:private unread [[] ()])

(defn ^{:stratum 0} prefixed
  "What a read that keeps reader conditionals takes a reader prefix, such as
   `'`, before FORM as, given WRAP, which builds the prefixed form from the
   form it takes: a mark holding both, as a platform that reads FORM as
   nothing prefixes the form after it."
  [wrap]
  (fn [form] (list ::prefix wrap form)))

(defn- ^{:stratum 0} marked? [mark form]
  (and (seq? form) (= mark (first form))))

(defn- ^{:stratum 0} kept [[forms owed] form]
  (cond
    (empty? owed)              [(conj forms form) owed]
    (= ::discard (peek owed))  [forms (pop owed)]
    :else                      (recur [forms (pop owed)] ((peek owed) form))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} discarded
  "What a read that keeps reader conditionals takes `#_ FORM NEXT` as,
   given edamame's `:uneval` map: NEXT when FORM reads as one form on every
   platform, and otherwise a mark of the discard and both forms, as a
   platform that reads FORM as nothing discards NEXT. So a `#_` before a
   conditional's key leaves the key. NEXT is returned as is when it is the
   bare `Object` edamame passes for a collection's end."
  [{:keys [uneval next]}]
  (let [whole? (not (or (reader-conditional? uneval) (marked? ::discard uneval) (marked? ::prefix uneval)))]
    (if (or whole? (identical? Object (class next))) next (list ::discard uneval next))))

(defn- ^{:stratum 1} read-step [feature state form]
  (let [step   (partial read-step feature)
        within #(first (reduce step unread %))]
    (cond
      (marked? ::discard form)                           (reduce step (update state 1 conj ::discard) (rest form))
      (marked? ::prefix form)                            (reduce step (update state 1 conj (second form)) [(last form)])
      (and (reader-conditional? form) (:splicing? form)) (reduce kept state (apply concat (filter sequential? (within (chosen feature form)))))
      (reader-conditional? form)                         (reduce kept state (within (chosen feature form)))
      (map? form)                                        (kept state (with-meta (into {} (map vec (partition 2 (within (apply concat form))))) (meta form)))
      (seq? form)                                        (kept state (with-meta (apply list (within form)) (meta form)))
      (coll? form)                                       (kept state (with-meta (into (empty form) (within form)) (meta form)))
      :else                                              (kept state form))))

(defn ^{:stratum 1} platforms
  "The platforms the reader conditionals in FORMS, read with them kept,
   name, as features such as `\":clj\"`; one nil platform, which takes only
   `:default` branches, when they name none."
  [forms]
  (or (seq (distinct (mapcat features forms))) [nil]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} platform-read
  "FORMS, read with their reader conditionals kept, as PLATFORM reads them.
   A platform reads a conditional as its own branch, else the `:default`
   one, else as nothing, and a spliced branch as the forms it holds. A
   discard drops, and a reader prefix such as `'` takes, the next form the
   platform reads, which after a conditional it reads as nothing is the form
   that follows, as Clojure's reader does. FORMS with no reader conditional
   read as themselves."
  [platform forms]
  (first (reduce (partial read-step platform) unread forms)))

;; Rich comment
(comment
  (platforms [(reader-conditional '(:clj (f) :cljs (g)) false) '(h)])              ; => (":clj" ":cljs")
  (platform-read ":cljs" [(reader-conditional '(:clj (f) :cljs (g)) false) '(h)])  ; => [(g) (h)]
  (platform-read ":clj" [(discarded {:uneval (reader-conditional '(:cljs (g)) false) :next '(h)})])  ; => []
  (platform-read ":cljs" [((prefixed #(list 'quote %)) (reader-conditional '(:clj (f)) false)) '(h)])  ; => [(quote (h))]
  (platform-read nil ['(h)]))  ; => [(h)]
