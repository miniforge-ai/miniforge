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
(ns ai.miniforge.effect-transaction.wire-text
  "The EDN text the store writes for a record's wire form, and the value it
   reads back from that text.

   Every `inst?` value prints as `#inst \"<ISO-8601>\"` wherever it sits,
   and `#inst` reads back as a java.time.Instant, the store's one instant
   type. An Instant or a java.sql.Timestamp keeps its nanoseconds. A
   java.util.Date reads back as the Instant of the same moment, not as a
   Date; `normalize-instants` gives a value in that read-back form. Text
   written before this namespace existed still reads: Clojure printed a
   Date as `#inst \"...-00:00\"`, which the same reader accepts.

   EDN has no sorted map or set, so one is written, and normalized, as a
   plain map or set. A map or set holding a Date and an Instant of the same
   moment as two keys is refused: written, they would read back as one.

   Printer bindings are fixed, so a caller's `*print-length*`,
   `*print-level*` or `*print-namespace-maps*` cannot change what is
   written.

   The walk, the printer and the EDN reader each recurse once per level of
   nesting, so a value nested deep enough overflows the stack, and a
   StackOverflowError is an Error that callers catching Exception do not
   catch. `past-bound` checks a value against `max-depth` and `max-parts`
   without recursing; the store calls it before it normalizes or prints a record.
   A symbol or keyword prints unescaped, so its text can hold forms nested far
   deeper than the value; `past-bound` also refuses one whose text does not
   read back as itself, text holding an unpaired surrogate, which UTF-8
   cannot encode, and any value that is not plain EDN data, whose printed
   form the walk cannot see into."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.messages :as msg]
   [clojure.edn :as edn]
   [clojure.walk :as walk])
  (:import
   [java.nio.charset CharsetEncoder StandardCharsets]
   [java.sql Timestamp]
   [java.time Instant]
   [java.util Collection Map]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-depth
  "Deepest nesting the store writes, counted as `past-bound` counts it:
   a record is depth 0, its proposal map depth 1. Not configuration: it
   guards the stack, and a larger value brings the overflow back. It equals
   runtime-signing's `max-depth`, so every record the runtime can sign
   passes the depth check; `max-parts` is a separate bound, which a signed
   record can still pass. Measured on JDK 21, the walk overflowed a 256 KiB thread
   stack at about 80 levels of nested maps before the JIT compiled it. At
   that cost, 64 levels take about a fifth of a 1 MiB stack."
  64)

(def ^{:stratum 0} max-parts
  "Most parts `past-bound` visits in one value, counted as it counts them.
   Not configuration: it bounds the check's own running time, so an infinite
   sequence nested less than `max-depth` deep is refused instead of walked
   forever."
  1000000)

(defn- ^{:stratum 0} unreadable-name?
  "True when `v` is a symbol or keyword whose printed text does not read back
   as `v`. The printer writes a name's text unescaped, so one name can print
   as many forms, nested past `max-depth`. Text that starts with whitespace,
   a comma, a dispatch `#` or another EDN reader macro character is refused
   unread: the reader would skip it or open a form there. The reader reads
   any other text as one token, without recursing, and stops where the
   token ends, so text holding more than the name reads back as another
   value."
  [v]
  (and (ident? v)
       (let [text (str v)
             start (first text)]
         (or (nil? start)
             (Character/isWhitespace (char start))
             (contains? #{\, \# \" \; \^ \( \) \[ \] \{ \} \\} start)
             ;; Plain try: effect-transaction has no slingshot dependency
             ;; (rule 211, case 1). The reader throws for an invalid token.
             (try
               (not= v (edn/read-string text))
               (catch Exception _ true))))))

(defn- ^{:stratum 0} unpaired-surrogate?
  "True when `v` is a string, character, symbol or keyword whose text holds
   a UTF-16 surrogate without its pair. UTF-8 cannot encode one, so the
   store would write `?` in its place."
  [v]
  (and (or (string? v) (char? v) (ident? v))
       (not (.canEncode ^CharsetEncoder (.newEncoder StandardCharsets/UTF_8)
                        ^CharSequence (str v)))))

(defn- ^{:stratum 0} plain-scalar?
  "True for a value EDN writes as one token or one tagged string: nil, a
   boolean, string, character, symbol, keyword, UUID, `inst?` value, or a
   number of a class the reader also makes. Any other Number prints its own
   `toString`, which can be any text."
  [v]
  (or (nil? v) (boolean? v) (string? v) (char? v) (ident? v) (uuid? v)
      (contains? #{Long Integer Short Byte Double Float java.math.BigInteger
                   java.math.BigDecimal clojure.lang.BigInt clojure.lang.Ratio}
                 (class v))
      (inst? v)))

(defn- ^{:stratum 0} children
  "The values one level below `v`: a map's keys and values, and a set's or
   sequence's items, as runtime-signing's canonical encoder counts them. A
   Java map or collection counts too, since the printer writes it as an EDN
   one. Empty, not nil, for an empty one. Nil for any other value, a record
   included: it prints as `#name{...}`, which the store does not read."
  [v]
  (cond
    (record? v) nil
    (or (map? v) (instance? Map v)) (mapcat (juxt key val) v)
    (or (coll? v) (instance? Collection v)) (sequence v)
    :else nil))

(defn- ^{:stratum 0} ->instant
  "The Instant `v` names when it is `inst?`, otherwise `v`. A
   java.sql.Timestamp keeps its nanoseconds through `.toInstant`. Any other
   `inst?` goes through `inst-ms`, the one accessor every `Inst` has, which
   is exact for a java.util.Date, whose precision is milliseconds;
   java.sql.Date has no `.toInstant` to call."
  [v]
  (cond
    (instance? Instant v) v
    (instance? Timestamp v) (.toInstant ^Timestamp v)
    (inst? v) (Instant/ofEpochMilli (inst-ms v))
    :else v))

(defn- ^{:stratum 0} read-instant
  "The Instant an `#inst` literal names, whatever its UTC offset."
  ^Instant [^CharSequence iso]
  (Instant/parse iso))

(defn- ^{:stratum 0} unsorted
  "`v` as the EDN reader gives it back: a sorted map or set as a plain one,
   which needs no comparator over the keys a walk puts in it. Anything else
   is `v`."
  [v]
  (cond
    (not (sorted? v)) v
    (map? v) (into {} v)
    (set? v) (into #{} v)
    :else v))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} walk-keys-kept
  "`value` with `f` applied to every node, children first, as
   `clojure.walk/postwalk` does, except that a sorted map or set is rebuilt
   unsorted first, and a map or set in which `f` makes two keys equal throws
   instead of keeping one of them."
  [f value]
  (let [v (unsorted value)
        out (walk/walk (partial walk-keys-kept f) f v)]
    (if (and (or (map? v) (set? v)) (not= (count value) (count out)))
      (throw (ex-info (msg/t :store/instant-keys-collide)
                      {:entries/before (count value) :entries/after (count out)}))
      out)))

(defn- ^{:stratum 1} inst-literal
  "`v` as an `#inst` tagged literal when it is `inst?`, otherwise `v`."
  [v]
  (if (inst? v)
    (tagged-literal 'inst (str (->instant v)))
    v))

(defn ^{:stratum 1} read-wire
  "The EDN value `text` holds, every `#inst` read as an Instant. Throws when
   `text` does not read."
  [^String text]
  (edn/read-string {:readers {'inst read-instant}} text))

(defn ^{:stratum 1} bound-refusal
  "The `:invalid-input` refusal for `record`, which passes `bound`, one of
   the bounds `past-bound` names."
  [record bound]
  (let [[subtype message] (case bound
                            :depth [:anomalies.effect-transaction/too-deep :store/too-deep]
                            :parts [:anomalies.effect-transaction/too-large :store/too-large]
                            :name [:anomalies.effect-transaction/unreadable-name :store/unreadable-name]
                            :surrogate [:anomalies.effect-transaction/unpaired-surrogate :store/unpaired-surrogate]
                            :plain [:anomalies.effect-transaction/not-plain-data :store/not-plain-data])]
    (anomaly/sub-anomaly :invalid-input subtype (msg/t message {:max-depth max-depth :max-parts max-parts})
                         {:effect/id (:effect/id record)
                          :effect/max-depth max-depth
                          :effect/max-parts max-parts})))

(defn ^{:stratum 1} past-bound
  "Nil when `value` is within the store's bounds; else the one it passes.
   `:depth` when a part sits deeper than `max-depth`, `value` itself at depth
   0 and its `children` one level below it. `:parts` when it holds more than
   `max-parts` parts, `value` counted as one. `:name` when a part is a symbol
   or keyword whose printed text does not read back as itself, since that
   text can nest deeper than the part. `:surrogate` when a part is text
   holding an unpaired UTF-16 surrogate, which UTF-8 cannot encode, so the
   store would write `?` in its place. `:plain` when a part is neither a
   `plain-scalar?` nor a collection `children` walks: an atom, an exception,
   a tagged literal or a record prints as forms the walk does not see. The
   walk keeps, on the heap, one
   frame per level: a depth and the parts at that depth not yet visited. It
   takes one part at a time, so it neither recurses nor realizes more of a
   collection than it visits: an infinite sequence is refused at the bound,
   or once its parts pass `max-parts` when it sits above the bound."
  [value]
  (loop [frames [[0 [value]]]
         taken 0]
    (let [[depth parts] (peek frames)]
      (cond
        (empty? frames) nil
        (empty? parts) (recur (pop frames) taken)
        (< max-depth depth) :depth
        (= max-parts taken) :parts
        (unreadable-name? (first parts)) :name
        (unpaired-surrogate? (first parts)) :surrogate
        (not (or (children (first parts)) (plain-scalar? (first parts)))) :plain
        :else (recur (conj (pop frames)
                           [depth (rest parts)]
                           [(inc depth) (children (first parts))])
                     (inc taken))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} normalize-instants
  "`value` with every `inst?` in it as the Instant `read-wire` reads back for
   it, so the instants in a record the store returns equal those it reads.
   Throws when a map or set in it holds two keys of the same moment.
   Recurses once per level: check `past-bound` first."
  [value]
  (walk-keys-kept ->instant value))

(defn ^{:stratum 2} print-wire
  "EDN text for `wire`, every `inst?` in it printed as `#inst`. Throws when
   a map or set in it holds two keys of the same moment. Recurses once per
   level: check `past-bound` first."
  ^String [wire]
  (binding [*print-length* nil
            *print-level* nil
            *print-meta* false
            *print-namespace-maps* false
            *print-dup* false
            *print-readably* true]
    (pr-str (walk-keys-kept inst-literal wire))))

(comment
  (read-wire (print-wire {:effect/observed {:at (Instant/now)}})))
