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
   Clojure source, or to a namespace's or record's parts, and to whole map
   entries and vector elements in EDN.

   The units are top-level forms, except that an `ns`, `defrecord`,
   `deftype`, `extend-type` or `extend-protocol` form gives its head (its
   opening symbol, the name, type or protocol after it, and a record's or
   type's fields) and each later element whole: a namespace's docstring
   and each clause, a record's protocols and each method implementation.
   They sit beside the head, not inside it, so a field added to a record
   edits its head alone and leaves its unchanged methods unedited. A part
   is placed by its form's opening symbol and how many forms before it that
   symbol opens, and a method is enclosed by the protocol, interface or
   type it implements, so a method swapped between two records, or between
   two types one extension covers, is edited. These parts only narrow the
   form: a line is edited only when it is also edited with every form
   whole, so nothing inside a form the base vouches for whole is edited,
   neither a comment between the methods of a record the diff reports as
   moved nor a method that an edit elsewhere copied.
   In EDN, a map's units are its
   head (its source before its first entry, from its key or its form's
   start) and its entries, key to value, and a nested map gives its own head
   and entries: one edited key of a message catalog leaves the catalog's
   other keys unedited. A vector's units are likewise its head and its
   elements, each element whole: one element added to a registry vector
   leaves the other elements unedited. A unit's context is the source of
   the heads that enclose it, after its top-level form's position in EDN, so
   a renamed key, a removed tag or two top-level maps merged into one edit
   every unit inside (and removing a whole form edits the units of the
   forms below).
   A unit is edited whole when the file at the task base cannot vouch for
   it. A base unit vouches for the units with its context and source text,
   and only when they do not outnumber the base copies of that text. A unit
   that holds a line the change added is counted against every unit, so a
   pasted copy is edited, even one inserted above its original; a unit that
   holds none is counted against the others that hold none, so the original
   stays unedited. An added line whose change lies outside a unit leaves
   the unit's text unchanged, and the unit unedited: closing delimiters
   moved onto or off an entry's line when the last entry below it is
   removed or a new one is appended, or an edited sibling on the same line.
   Such a line is edited on its own only when it holds more than
   whitespace, commas and closing delimiters outside its units, such as an
   added trailing comment. Matching text covers the changes that add no
   line in the unit: a removed `^:private` or `#_` prefix, an unwrapped
   `(comment ...)`, a deleted body line. An added line outside every unit
   is edited on its own. Other files are edited exactly on their added
   lines.

   Forms are located with edamame, which reads past aliases, reader
   conditionals and tagged literals it cannot resolve, so one unknown
   `::alias/kw` does not end the read. Content it cannot read is an
   anomaly: nothing in it can be placed inside or outside an edit."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.gate.messages :as msg]
            [clojure.set :as set]
            [clojure.string :as str]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private form-extensions
  "File extensions whose content is read as top-level forms."
  #{"clj" "cljc" "cljs" "bb" "edn"})

(def ^{:stratum 0} ^:private data-extension
  "Extension of EDN data files, whose map entries and vector elements are
   independent units."
  "edn")

(def ^{:stratum 0} ^:private split-forms
  "Top-level Clojure forms split into their head and parts, by the symbol
   that opens them: :head, how many of the form's elements, that symbol
   included, make up its head, and :grouped?, true when each method belongs
   to the latest element before it that is not a list (its protocol,
   interface or type), as `clojure.core` groups them. Each element after
   the head is a part: a record's or type's protocols and method
   implementations, an extension's types or protocols and methods, a
   namespace's docstring, attribute map and clauses. Any other form, such
   as a `defn`, stays whole."
  '{ns              {:head 2}
    defrecord       {:head 3 :grouped? true}
    deftype         {:head 3 :grouped? true}
    extend-type     {:head 2 :grouped? true}
    extend-protocol {:head 2 :grouped? true}})

(def ^{:stratum 0} ^:private structural-residue
  "What a line may hold outside the units on it without being an edit of
   its own: whitespace, commas and closing delimiters, which a removed or
   appended last entry moves onto the line above. Whitespace is what the
   reader skips, `Character/isWhitespace`, not only ASCII."
  #"[\p{javaWhitespace},)\]}]*")

(def ^{:stratum 0} ^:private stratum-labels
  "[pattern replacement] pairs that remove the stratum label stratum-lint
   writes in a form's metadata: a label alone (`^{:stratum 1} `), and a
   label first in a map with other keys (`^{:stratum 1 :private true}`).
   Neither crosses a line, so every line keeps its number."
  [[#"\^\{:stratum \d+\}[ \t]*" ""]
   [#"\^\{:stratum \d+ " "^{"]])

(def ^{:stratum 0} ^:private def-head
  "The head of a `(def…` form, where stratum-lint writes a label: its
   opening symbol and the metadata after it, each a map or a keyword or
   symbol, up to the def's name, with the spaces before the name. A map
   ends at a string, comment, character literal or reader dispatch (`#`)
   in it, such as a `:doc` or a `#!` comment, and the head ends at metadata
   that starts with `#`, such as `^#_x`. A label is then matched only where
   stratum-lint writes it, alone or first in a map, and never in a
   literal's text or where a comment or discard gives it to another form."
  #"\(def[^\p{javaWhitespace},\";'@^`~()\[\]{}\\]*+(?:[\p{javaWhitespace},]++\^(?:\{[^{}\";\\#]*+\}?|[^\p{javaWhitespace},\";'@^`~()\[\]{}\\#][^\p{javaWhitespace},\";'@^`~()\[\]{}\\]*+))*+[ \t]*+")

(def ^{:stratum 0} ^:private source-extensions
  "Extensions of the files stratum-lint writes labels in: the Clojure
   source it collects from a directory (its `clojure-files`), and the
   files this repo's lint gate passes it (`.miniforge/config.edn`)."
  #{"clj" "cljc"})

(defn- ^{:stratum 0} line-offsets
  "The offset in CONTENT at which each of its lines starts, the first line
   first. A line ends at a line feed, a carriage return, or both, as the
   reader counts lines."
  [content]
  (let [matcher (re-matcher #"\r\n|\r|\n" content)]
    (loop [offsets [0]]
      (if (.find matcher)
        (recur (conj offsets (.end matcher)))
        offsets))))

(defn- ^{:stratum 0} span-offset
  "The offset at which SPAN, a form's span (`form-spans`), starts in the
   content whose lines start at OFFSETS (`line-offsets`): its :start line
   and :start-col column, both counted from 1."
  [offsets {:keys [start start-col]}]
  (+ (offsets (dec start)) (dec start-col)))

(defn- ^{:stratum 0} replaced
  "TEXT with each match of PATTERN replaced by REPLACEMENT, a
   [pattern replacement] pair of `stratum-labels`."
  [text [pattern replacement]]
  (str/replace text pattern replacement))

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

(defn- ^{:stratum 0} with-parts
  "LOCATED, a value edamame read as `{:obj :loc}`, with its :parts, each
   [start value split?]: a map's entries, starting at their keys, whose
   values split in turn, or a vector's elements, each kept whole; nil for
   any other value."
  [{:keys [obj] :as located}]
  (assoc located :parts (cond (map? obj)    (map (fn [[k v]] [(:loc k) v true]) obj)
                              (vector? obj) (map (fn [e] [(:loc e) e false]) obj))))

(defn- ^{:stratum 0} unit-bounds
  "[position heads from to] for each unit of LOCATED, a top-level form of
   EDN data read with `{:obj :loc :parts}` at every level (see
   `with-parts`): POSITION as given (the form's index), the [from to]
   locations of the heads enclosing the unit (HEADS), and the unit's
   edamame start and end locations. Its unit starts at FROM (its own start,
   or its key's in a map entry). A value is one unit, except where SPLIT?
   is true, as it is for the form and a map entry's value: there a
   non-empty map whose keys all carry a location, or a non-empty vector,
   gives its head, from FROM to its first key's or element's start, and its
   parts' units instead. A map entry is a unit from its key to its value's
   end, and a map or vector value gives its own head and parts. A vector
   element is one unit, never split: sibling element maps have alike heads,
   so the base could not tell which element an entry belongs to. A
   namespaced or metadata-prefixed map, or a metadata-prefixed vector, is
   read wrapped once more, so it is a map whose keys carry no location, and
   it stays one unit."
  ([position located] (unit-bounds true position [] (:loc located) located))
  ([split? position heads from {:keys [loc parts]}]
   (if (and split? (seq parts) (every? (comp map? first) parts))
     (let [first-part (first (sort-by (juxt :row :col) (map first parts)))
           head       [from {:end-row (:row first-part) :end-col (:col first-part)}]
           inner      (conj heads head)]
       (cons (into [position heads] head)
             (mapcat (fn [[start v split?]] (unit-bounds split? position inner start v)) parts)))
     [[position heads from loc]])))

(defn- ^{:stratum 0} kind-positions
  "The position the parts of each of FORMS, top-level forms read as
   `{:obj :loc}`, carry: the symbol opening the form (nil when none does)
   and how many earlier FORMS that symbol opens. A method of a file's
   second record is thus told apart from the first record's, while a
   renamed record, retagged metadata on its name, or a form of another kind
   inserted above leaves its parts' position unchanged."
  [forms]
  (let [kinds (map (fn [{:keys [obj]}] (when (seq? obj) (:obj (first obj)))) forms)]
    (map (fn [kind seen] [kind (get seen kind 0)])
         kinds
         (reductions (fn [seen kind] (update seen kind (fnil inc 0))) {} kinds))))

(defn- ^{:stratum 0} code-unit-bounds
  "[position heads from to] for each unit of LOCATED, a top-level form of
   Clojure source read as `unit-bounds` reads one. The form is one unit
   with no position, unless it is a list opened by a symbol SPLITS maps to
   a :head of N with elements after its first N: its head, from its start
   to its Nth element's end, is then a unit with no position, and each
   later element is a part, whole, at POSITION (see `kind-positions`). No
   head text encloses a part, so a changed field vector edits its record's
   head alone. In a form SPLITS marks :grouped?, a part's one head is the
   latest part at or before it that is not a list: the protocol, interface
   or type a method implements."
  [splits position {:keys [obj loc]}]
  (let [{:keys [head grouped?] :or {head 0}} (when (seq? obj) (get splits (:obj (first obj))))
        [opening parts] (split-at head obj)
        group-of        (fn [latest {part :obj at :loc}] (if (seq? part) latest at))
        groups          (if grouped? (rest (reductions group-of nil parts)) (repeat nil))]
    (if (and (pos? head) (seq parts))
      (cons [nil [] loc (:loc (last opening))]
            (map (fn [{at :loc} group] [position (if group [[group group]] []) at at]) parts groups))
      [[nil [] loc loc]])))

(defn- ^{:stratum 0} span-lines
  "Every line number of FORM, from its :start to its :end."
  [{:keys [start end]}]
  (range start (inc end)))

(defn- ^{:stratum 0} within-form?
  "True when LINE lies inside one of FORMS."
  [forms line]
  (boolean (some (fn [{:keys [start end]}] (<= start line end)) forms)))

(defn- ^{:stratum 0} covered-columns
  "The 0-based columns of TEXT, line LINE, that FORM covers, none when it
   does not hold the line, given its :start and :end lines and its 1-based
   :start-col and :end-col (the end column exclusive)."
  [line text {:keys [start end start-col end-col]}]
  (when (<= start line end)
    (range (if (= line start) (min (dec start-col) (count text)) 0)
           (if (= line end) (min (dec end-col) (count text)) (count text)))))

(defn- ^{:stratum 0} uncovered-text
  "TEXT's characters at none of the COVERED columns, a set."
  [text covered]
  (apply str (keep-indexed (fn [i c] (when-not (covered i) c)) text)))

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

(defn- ^{:stratum 1} unlabelled-at
  "CONTENT with the stratum label removed (`stratum-labels`) from the head
   of the def form that starts at OFFSET (`def-head`); CONTENT as it is
   when the form there is no def form."
  [content offset]
  (let [matcher (doto (re-matcher def-head content) (.region offset (count content)))]
    (if (.lookingAt matcher)
      (str (subs content 0 offset)
           (reduce replaced (.group matcher) stratum-labels)
           (subs content (.end matcher)))
      content)))

(defn- ^{:stratum 1} unmatched-forms
  "FORMS the base cannot vouch for: every form whose :context and :text
   more FORMS share than BASE-FORMS hold, or whose :text and context
   without its position do. Which of such copies is the new one cannot be
   told apart, so none is vouched for: a position tells top-level maps, or
   the parts of two records, apart, yet a copy activated at another
   position (a deleted `#_` line) still outnumbers the base."
  [forms base-forms]
  (let [placed   (outnumbered (juxt :context :text) forms base-forms)
        unplaced (outnumbered (juxt (comp rest :context) :text) forms base-forms)]
    (filterv (some-fn placed unplaced) forms)))

(defn- ^{:stratum 1} foreign-text?
  "True when LINE of LINE-TEXTS holds more than structural residue outside
   the FORMS on it: an addition beside a unit, such as a trailing comment,
   that leaves the unit's own text unchanged."
  [line-texts forms line]
  (let [text (get line-texts (dec line) "")]
    (->> forms
         (mapcat (partial covered-columns line text))
         set
         (uncovered-text text)
         (re-matches structural-residue)
         not)))

(defn ^{:stratum 1} form-file?
  "True when PATH's content is read as top-level forms."
  [path]
  (contains? form-extensions (file-extension path)))

(defn- ^{:stratum 1} data-file?
  "True when PATH is EDN data, whose maps and vectors are split into their
   entries and elements."
  [path]
  (= data-extension (file-extension path)))

(defn ^{:stratum 1} form-spans
  "{:start :end :start-col :end-col :text :context} for each unit of
   CONTENT, in order of its first line: its first and last line, the column
   it starts at on its first line and the one it ends before on its last
   (both 1-based), its source text, and its context: its top-level form's
   position (in EDN data its index; in Clojure source a part's form's
   symbol and count, see `kind-positions`; nil elsewhere) followed by the
   source texts of the heads enclosing it. A unit is a top-level form, or
   the head or a part of one SPLITS names (`split-forms` unless given; see
   `code-unit-bounds`); in EDN data (DATA? true), a map's head or entry or
   a vector's head or element (see `unit-bounds`). An :invalid-input
   anomaly when edamame cannot read CONTENT. Every syntax is enabled,
   aliases stay unresolved but distinct, and reader conditionals are kept
   whole. CONTENT is read once with its values and tagged literals kept
   whole, so an invalid literal (a duplicate map key, an `#inst` that is no
   date) is refused, then again with every value read with its location
   and parts (`with-parts`): locations alone would hide duplicates. In that
   read a tag's reader unwraps its value, so a tagged literal is wrapped
   once."
  ([content data?] (form-spans content data? split-forms))
  ([content data? splits]
   (try+
     (let [opts   {:all          true
                   :read-cond    :preserve
                   :auto-resolve alias-namespace}
           lines  (vec (str/split-lines content))
           text   (partial span-text lines)
           bounds (if data? unit-bounds (partial code-unit-bounds splits))
           span   (fn [[position heads from to]]
                    {:start (:row from) :end (:end-row to)
                     :start-col (:col from) :end-col (:end-col to)
                     :text (text [from to]) :context (into [position] (map text heads))})]
       (edamame/parse-string-all content (assoc opts :readers tagged-reader))
       (let [located (edamame/parse-string-all content (assoc opts
                                                              :readers     (constantly :obj)
                                                              :postprocess with-parts))]
         (->> located
              (mapcat bounds (if data? (range) (kind-positions located)))
              (map span)
              (sort-by :start)
              vec)))
     (catch [:type :edamame/error] _
       (anomaly/exception-anomaly :invalid-input (msg/t :edited-forms/unreadable)
                                  (:throwable &throw-context)))
     ;; tools.reader, which edamame reads strings and character literals
     ;; with, refuses a bad escape or character name with its own ex-info.
     (catch [:type :reader-exception] _
       (anomaly/exception-anomaly :invalid-input (msg/t :edited-forms/unreadable)
                                  (:throwable &throw-context)))
     ;; A built-in tag reader refuses an invalid literal with a plain
     ;; RuntimeException rather than an edamame error.
     (catch RuntimeException e
       (anomaly/exception-anomaly :invalid-input (msg/t :edited-forms/unreadable) e)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} without-stratum-labels
  "CONTENT, the content of PATH, with the stratum label removed from the
   head of each of its top-level forms (`unlabelled-at`), as edamame reads
   them (`form-spans`), and each line kept at its number, so that a form
   whose only change is its label reads as its base copy. stratum-lint
   writes labels only there, and only in Clojure source
   (`source-extensions`): a label inside a form, quoted or nested, or in
   EDN data, a string or a comment, is a value or a remark, and changing it
   is an edit. CONTENT as it is in any other file, and when edamame cannot
   read it (`edited-lines` then reports that it cannot be placed). Nil for
   nil."
  [path content]
  (let [spans (when (and content (contains? source-extensions (file-extension path)))
                (form-spans content false {}))]
    (if (or (nil? spans) (anomaly/anomaly? spans))
      content
      (let [offsets (line-offsets content)]
        (->> spans
             (map (partial span-offset offsets))
             (sort >)
             (reduce unlabelled-at content))))))

(defn ^{:stratum 2} edited-lines
  "The set of CONTENT's line numbers a change edits, given BASE (PATH's
   content at the task base, nil when the file is new) and the set of
   lines the change ADDED. In a form file, the lines of every edited unit
   (see the namespace docstring), the added lines outside every unit and
   the added lines that hold more than structural residue beside their
   units; an anomaly when CONTENT or BASE cannot be read. In Clojure
   source, the units split the forms SPLITS names into head and parts
   (`split-forms` unless given; see `form-spans`), and without SPLITS a
   line is edited only when the reading with every form whole edits it
   too, so the parts only narrow that reading. In any other file, the added
   lines."
  ([path content base added]
   (let [split (edited-lines path content base added split-forms)]
     (if (or (data-file? path) (anomaly/anomaly? split))
       split
       (set/intersection split (edited-lines path content base added {})))))
  ([path content base added splits]
   (if-not (form-file? path)
     (set added)
     (let [data?      (data-file? path)
           forms      (form-spans content data? splits)
           base-forms (if base (form-spans base data? splits) [])]
       (cond
         (anomaly/anomaly? forms)      forms
         (anomaly/anomaly? base-forms) base-forms
         :else (let [{touched true untouched false} (group-by #(holds-added? added %) forms)
                     {inside true outside false}    (group-by #(within-form? forms %) added)
                     unvouched                      (set (unmatched-forms forms base-forms))
                     edited-units                   (concat (filter unvouched touched)
                                                            (unmatched-forms untouched base-forms))
                     line-texts                     (vec (str/split-lines content))]
                 (-> (set outside)
                     (into (filter (partial foreign-text? line-texts forms)) inside)
                     (into (mapcat span-lines) edited-units))))))))
