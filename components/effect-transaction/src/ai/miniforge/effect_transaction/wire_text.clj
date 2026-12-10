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
   written."
  (:require
   [ai.miniforge.effect-transaction.messages :as msg]
   [clojure.edn :as edn]
   [clojure.walk :as walk])
  (:import
   [java.sql Timestamp]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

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

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} normalize-instants
  "`value` with every `inst?` in it as the Instant `read-wire` reads back for
   it, so the instants in a record the store returns equal those it reads.
   Throws when a map or set in it holds two keys of the same moment."
  [value]
  (walk-keys-kept ->instant value))

(defn ^{:stratum 2} print-wire
  "EDN text for `wire`, every `inst?` in it printed as `#inst`. Throws when
   a map or set in it holds two keys of the same moment."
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
