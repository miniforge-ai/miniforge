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
(ns ai.miniforge.gate.edited-forms
  "The lines of a file a change edits, widened to whole top-level forms in
   Clojure source and to whole map entries in EDN.

   The units are top-level forms, except in EDN, where a map's units are its
   head (its source before its first entry, from its key or its form's
   start) and its entries, key to value, and a nested map gives its own head
   and entries: one edited key of a message catalog leaves the catalog's
   other keys unedited. A unit's context is the source of the heads that
   enclose it, after its top-level form's position in EDN, so a renamed
   key, a removed tag or two top-level maps merged into one edit every unit
   inside (and removing a whole form edits the units of the forms below).
   A unit is edited whole when it holds a line the change added, or when
   the file at the task base cannot vouch for it. A base unit vouches for
   the units with its context and source text that hold no added line,
   and only when they do not outnumber the base copies of that text.
   Matching text covers the changes that add no line in the unit: a removed
   `^:private` or `#_` prefix, an unwrapped `(comment ...)`, a deleted body
   line. Holding an added line covers a pasted copy, even one inserted
   above its original. An added line outside every unit is edited on its
   own. Other files are edited exactly on their added lines.

   Forms are located with edamame, which reads past aliases, reader
   conditionals and tagged literals it cannot resolve, so one unknown
   `::alias/kw` does not end the read. Content it cannot read is an
   anomaly: nothing in it can be placed inside or outside an edit."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.gate.messages :as msg]
            [clojure.string :as str]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private form-extensions
  "File extensions whose content is read as top-level forms."
  #{"clj" "cljc" "cljs" "bb" "edn"})

(def ^{:stratum 0} ^:private data-extension
  "Extension of EDN data files, whose map entries are independent units."
  "edn")

(defn- ^{:stratum 0} file-extension
  "PATH's extension without its dot, nil when it has none."
  [path]
  (second (re-find #"\.([^./]+)$" (str path))))

(defn- ^{:stratum 0} alias-namespace
  "The namespace an auto-resolved keyword is read into when no alias map is
   known: one per alias (`::k` has the alias :current) that no keyword
   literal can name, since it holds a space. So `::k` and `:user/k` stay
   distinct, as they are in Clojure."
  [alias]
  (symbol (str "auto-resolved " alias)))

(defn- ^{:stratum 0} tagged-reader
  "A reader for TAG. A built-in tag (`#inst`, `#uuid`) reads as Clojure
   reads it, so an invalid literal is refused; any other tag keeps itself
   with its value, so `#demo/tag \"x\"` and the string \"x\" stay distinct."
  [tag]
  (get default-data-readers tag (partial tagged-literal tag)))

(defn- ^{:stratum 0} span-text
  "The source text LINES hold from edamame location FROM's start to TO's
   end (1-based columns, the end column exclusive)."
  [lines [{:keys [row col]} {:keys [end-row end-col]}]]
  (let [rows (subvec lines (dec row) (min end-row (count lines)))
        final (dec (count rows))]
    (str/join "\n" (map-indexed (fn [i line]
                                  (subs line
                                        (if (zero? i) (min (dec col) (count line)) 0)
                                        (if (= i final) (min (dec end-col) (count line)) (count line))))
                                rows))))

(defn- ^{:stratum 0} unit-bounds
  "[position heads from to] for each unit of LOCATED, a top-level form read
   with `{:obj :loc}` at every level: POSITION as given (the form's index in
   EDN data, nil elsewhere), the [from to] locations of the map heads
   enclosing the unit (HEADS), and the unit's edamame start and end
   locations. Its unit starts at FROM (its own start, or its key's in a map
   entry). The form is one unit, except in EDN data (DATA? true), where a
   non-empty map whose keys all carry a location gives its head, from FROM
   to its first key's start, and its entries' units instead: an entry is a
   unit from its key to its value's end, and a nested map gives its own
   head and entries. A namespaced or metadata-prefixed map is read wrapped
   once more, so its keys carry no location, and it stays one unit."
  ([data? position located] (unit-bounds data? position [] (:loc located) located))
  ([data? position heads from {:keys [obj loc]}]
   (if (and data? (map? obj) (seq obj) (every? (comp map? :loc) (keys obj)))
     (let [first-key (first (sort-by (juxt :row :col) (map :loc (keys obj))))
           head      [from {:end-row (:row first-key) :end-col (:col first-key)}]
           inner     (conj heads head)]
       (cons (into [position heads] head)
             (mapcat (fn [[k v]] (unit-bounds data? position inner (:loc k) v)) obj)))
     [[position heads from loc]])))

(defn- ^{:stratum 0} span-lines
  "Every line number of FORM, from its :start to its :end."
  [{:keys [start end]}]
  (range start (inc end)))

(defn- ^{:stratum 0} within-form?
  "True when LINE lies inside one of FORMS."
  [forms line]
  (boolean (some (fn [{:keys [start end]}] (<= start line end)) forms)))

(defn- ^{:stratum 0} holds-added?
  "True when FORM holds one of the ADDED lines."
  [added {:keys [start end]}]
  (boolean (some #(<= start % end) added)))

(defn- ^{:stratum 0} outnumbered
  "A predicate true of a form whose SOURCE (a function of a form) more
   FORMS share than BASE-FORMS hold."
  [source forms base-forms]
  (let [base  (frequencies (map source base-forms))
        found (frequencies (map source forms))]
    #(> (get found (source %) 0) (get base (source %) 0))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} unmatched-forms
  "FORMS the base cannot vouch for: every form whose :context and :text
   more FORMS share than BASE-FORMS hold, or whose :text and context
   without its position do. Which of such copies is the new one cannot be
   told apart, so none is vouched for: a position tells top-level maps
   apart, yet a copy activated at another position (a deleted `#_` line)
   still outnumbers the base."
  [forms base-forms]
  (let [placed   (outnumbered (juxt :context :text) forms base-forms)
        unplaced (outnumbered (juxt (comp rest :context) :text) forms base-forms)]
    (filterv (some-fn placed unplaced) forms)))

(defn ^{:stratum 1} form-file?
  "True when PATH's content is read as top-level forms."
  [path]
  (contains? form-extensions (file-extension path)))

(defn- ^{:stratum 1} data-file?
  "True when PATH is EDN data, whose maps are split into their entries."
  [path]
  (= data-extension (file-extension path)))

(defn ^{:stratum 1} form-spans
  "{:start :end :text :context} for each unit of CONTENT, in order of its
   first line: its first and last line, its source text, and its context:
   its top-level form's position (in EDN data, nil elsewhere) followed by
   the source texts of the map heads enclosing it. A unit is a top-level
   form, or in EDN data (DATA? true) a map's head or entry (see
   `unit-bounds`). An :invalid-input anomaly when edamame cannot read
   CONTENT. Every syntax is enabled, aliases stay unresolved but distinct,
   and reader conditionals are kept whole. CONTENT is read once with its
   values and tagged literals kept whole, so an invalid literal (a duplicate
   map key, an `#inst` that is no date) is refused, then again with every
   value read with its location: locations alone would hide duplicates. In
   that read a tag's reader unwraps its value, so a tagged literal is
   wrapped once."
  [content data?]
  (try+
    (let [opts      {:all          true
                     :read-cond    :preserve
                     :auto-resolve alias-namespace}
          lines     (vec (str/split-lines content))
          text      (partial span-text lines)
          positions (if data? (range) (repeat nil))
          span      (fn [[position heads from to]]
                      {:start (:row from) :end (:end-row to) :text (text [from to])
                       :context (into [position] (map text heads))})]
      (edamame/parse-string-all content (assoc opts :readers tagged-reader))
      (->> (edamame/parse-string-all content (assoc opts
                                                    :readers     (constantly :obj)
                                                    :postprocess identity))
           (mapcat (partial unit-bounds data?) positions)
           (map span)
           (sort-by :start)
           vec))
    (catch [:type :edamame/error] _
      (anomaly/exception-anomaly :invalid-input (msg/t :edited-forms/unreadable)
                                 (:throwable &throw-context)))
    ;; A built-in tag reader refuses an invalid literal with a plain
    ;; RuntimeException rather than an edamame error.
    (catch RuntimeException e
      (anomaly/exception-anomaly :invalid-input (msg/t :edited-forms/unreadable) e))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} edited-lines
  "The set of CONTENT's line numbers a change edits, given BASE (PATH's
   content at the task base, nil when the file is new) and the set of
   lines the change ADDED. In a form file, the lines of every edited unit
   (see the namespace docstring) plus the added lines outside every unit;
   an anomaly when CONTENT or BASE cannot be read. In any other file, the
   added lines."
  [path content base added]
  (if-not (form-file? path)
    (set added)
    (let [data?      (data-file? path)
          forms      (form-spans content data?)
          base-forms (if base (form-spans base data?) [])]
      (cond
        (anomaly/anomaly? forms)      forms
        (anomaly/anomaly? base-forms) base-forms
        :else (let [{touched true untouched false} (group-by #(holds-added? added %) forms)]
                (into (set (remove #(within-form? forms %) added))
                      (mapcat span-lines)
                      (concat touched (unmatched-forms untouched base-forms))))))))
