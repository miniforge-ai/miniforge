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
(ns ai.miniforge.pipeline-plan.checks
  "The checks a request must pass before admission builds a plan from it:
   the request schema, plain data that reads back as the same EDN, unique
   stage names, known dependencies and no dependency cycle."
  (:require
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.dag-primitives.interface :as dag]
   [ai.miniforge.pipeline-plan.schema :as schema]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} collection-key-map? [x]
  (and (map? x) (some coll? (keys x))))

(defn- ^{:stratum 0} unordered-numbers?
  "True for a map whose keys, or a set whose elements, hold at any depth
   numbers content hashing cannot order consistently. It sorts keys and
   elements with `compare`, which throws between a ratio and a decimal it
   cannot write exactly (1/3 and 0.4M), and finds equal numbers of
   different types (1 and 1.0, 1 and 1M, 1/2 and 0.5) the same. Members
   it cannot tell apart that way are compared by printed text instead, so
   `#{[1 :a] [1.0 \"s\"] [1 \"t\"]}` sorts in a cycle, by insertion
   order, and equal values can hash apart.

   The numbers are grouped by double value, then by exact value, so the
   check is one pass however often a number repeats. Within one double
   value, a double beside any other type is equal but not `=`; two exact
   numbers are when their decimals, trailing zeros dropped, match. A ratio
   keys itself: it never equals an integer, and a ratio beside a decimal
   is refused by the first clause."
  [x]
  (let [members (cond
                  (map? x) (keys x)
                  (set? x) (seq x))
        numbers (filter number? (tree-seq coll? seq members))
        exact   (fn [n] (if (ratio? n) n (.stripTrailingZeros ^BigDecimal (bigdec n))))
        apart?  (fn [same-double]
                  (let [values (distinct same-double)
                        exacts (remove float? values)]
                    (and (next values)
                         (or (and (some float? values) (seq exacts))
                             (some next (vals (group-by exact exacts)))))))]
    (boolean (and members
                  (or (and (some ratio? numbers) (some decimal? numbers))
                      (some apart? (vals (group-by double numbers))))))))

(defn- ^{:stratum 0} mixed-columns?
  "True for a set whose sequential members of one length hold, in one
   position, non-nil elements of two kinds, or nested sequential elements
   that do. Content hashing sorts set elements with `compare`, which
   orders two vectors of one length element by element and throws at the
   first position whose elements differ in kind (`z` and `true`); it then
   compares their printed text instead. Text and `compare` disagree on
   some kinds: symbols sort namespace first, `z` before `a/b`, while
   `a/b` prints before `z`. So `#{[z 1] [a/b 2] [true 3]}` sorts in a
   cycle, by insertion order, and equal sets hash apart. With one kind
   per position, two vectors either compare or, past an equal prefix,
   both fall back to text, and the order is total either way.

   Some sets refused here sort the same in any order: `#{[:a 1] [:b \"s\"]}`
   never compares 1 with \"s\". One kind per position is the rule that
   holds without comparing members pairwise."
  [x]
  (letfn [(kind [e]
            (cond
              (nil? e)        nil
              (boolean? e)    :boolean
              (number? e)     :number
              (sequential? e) :sequential
              (map? e)        :map
              (set? e)        :set
              :else           (class e)))
          (mixed? [members]
            (some (fn [same-length]
                    (some (fn [column]
                            (let [kinds (set (keep kind column))]
                              (or (next kinds)
                                  (and (= kinds #{:sequential})
                                       (mixed? (distinct column))))))
                          (apply map vector same-length)))
                  (vals (group-by count (filter sequential? members)))))]
    (boolean (and (set? x) (mixed? (seq x))))))

(defn- ^{:stratum 0} spelled-apart?
  "True for a number that equals another number written differently, so
   equal requests would hash apart: an N integer that fits a long, a
   BigInteger, a decimal with a trailing zero or a negative scale (1.0M,
   1E+2M), and negative zero as a Double or a Float."
  [x]
  (cond
    (instance? clojure.lang.BigInt x)  (<= Long/MIN_VALUE x Long/MAX_VALUE)
    (instance? java.math.BigInteger x) true
    (decimal? x)                       (let [scale    (.scale ^BigDecimal x)
                                             unscaled (.unscaledValue ^BigDecimal x)]
                                         (or (neg? scale)
                                             (and (pos? scale) (zero? (rem unscaled 10)))))
    (float? x)                         (and (zero? x) (neg? (Math/copySign 1.0 (double x))))
    :else                              false))

(defn- ^{:stratum 0} plain-node?
  "True for the collections EDN reads (hash maps, vectors, hash sets, lists,
   and the map entries a map's seq holds), and for nil, strings,
   characters, keywords, symbols, booleans, immutable numbers and UUIDs.
   Functions, atoms, records, sorted collections (their comparator is a
   function, and a custom one can make assoc replace a key instead of
   adding one), other collection types, Java collections, mutable numbers
   (an AtomicLong prints and compares as its integer, so read-back passes
   it) and other objects are not plain data."
  [x]
  (if (coll? x)
    (contains? #{clojure.lang.PersistentArrayMap clojure.lang.PersistentHashMap
                 clojure.lang.PersistentVector clojure.lang.MapEntry clojure.lang.PersistentHashSet
                 clojure.lang.PersistentList clojure.lang.PersistentList$EmptyList}
               (class x))
    (or (nil? x) (string? x) (char? x) (keyword? x) (symbol? x) (boolean? x) (uuid? x)
        (contains? #{java.lang.Long java.lang.Integer java.lang.Short java.lang.Byte
                     java.lang.Double java.lang.Float java.math.BigInteger java.math.BigDecimal
                     clojure.lang.BigInt clojure.lang.Ratio}
                   (class x)))))

(defn- ^{:stratum 0} reads-back?
  "True when `x`'s canonical EDN reads back as an equal value and encodes
   to UTF-8 without loss, so a plan built from it survives the wire and the
   ids and hashes built from its UTF-8 bytes stay distinct. A keyword with
   a space, a float, NaN or a lone UTF-16 surrogate (which UTF-8 encodes
   as `?`) does not."
  [x]
  (try+
    (let [text  (hash/canonical-edn x)
          bytes (.getBytes ^String text StandardCharsets/UTF_8)
          utf8  (String. bytes StandardCharsets/UTF_8)]
      (and (= text utf8)
           (= x (edn/read-string text))))
    (catch Exception _ false)
    (catch map? _ false)))

(defn- ^{:stratum 0} duplicate-name [stages]
  (->> stages (map :stage/name) frequencies (filter #(< 1 (val %))) ffirst))

(defn- ^{:stratum 0} unknown-dependency
  "{:stage :dependency} for the first dependency that names no stage."
  [stages]
  (let [names (set (map :stage/name stages))]
    (first (for [stage      stages
                 dependency (get stage :stage/dependencies [])
                 :when      (not (contains? names dependency))]
             {:stage      (:stage/name stage)
              :dependency dependency}))))

(defn- ^{:stratum 0} dependency-entry [stage]
  [(:stage/name stage) (set (get stage :stage/dependencies []))])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cycle-names
  "The names of the stages a dependency cycle leaves unordered (those on it
   and those after it), joined, or nil when every stage has an order."
  [stages]
  (let [sorted (dag/topological-sort (into {} (map dependency-entry) stages))]
    (when-not (dag/ok? sorted)
      (let [failure (dag/unwrap-anomaly sorted)]
        (str/join ", " (sort (get-in failure [:anomaly/data :error-data :cycle-nodes])))))))

(defn- ^{:stratum 1} plain-data? [x]
  (every? plain-node? (tree-seq coll? seq x)))

(defn- ^{:stratum 1} numbers-spelled-apart? [x]
  (some spelled-apart? (tree-seq coll? seq x)))

(defn- ^{:stratum 1} numbers-unordered? [x]
  (some unordered-numbers? (tree-seq coll? seq x)))

(defn- ^{:stratum 1} columns-mixed? [x]
  (some mixed-columns? (tree-seq coll? seq x)))

(defn- ^{:stratum 1} collection-keyed?
  "True when a map anywhere in `x` has a collection as a key. Content hashing
   leaves such keys as they print, so equal maps keyed by `(1 2)` and
   `[1 2]`, or by maps built in different orders, hash differently."
  [x]
  (some collection-key-map? (tree-seq coll? seq x)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request-problem
  "Why `request` cannot be admitted, as [message-key params], or nil when
   it passes every check. Plain data is checked first, before the schema
   reads the request: a sorted map's comparator runs on every lookup and
   can throw, and the plain-data check refuses a sorted map by its class
   without calling it."
  [request]
  (let [plain?  (and (plain-data? request) (reads-back? request))
        valid?  (and plain? (schema/valid-request? request))
        keyed?  (and valid? (collection-keyed? request))
        apart?  (and valid? (numbers-spelled-apart? request))
        mixed?  (and valid? (numbers-unordered? request))
        columns (and valid? (columns-mixed? request))
        stages  (when valid? (get-in request [:request/pipeline :pipeline/stages]))
        dup     (duplicate-name stages)
        unknown (unknown-dependency stages)
        cycle   (when-not unknown (cycle-names stages))]
    (cond
      (not plain?) [:admit/not-plain-data {}]
      (not valid?) [:admit/invalid-request {}]
      keyed?       [:admit/collection-key {}]
      apart?       [:admit/number-spelling {}]
      mixed?       [:admit/unordered-numbers {}]
      columns      [:admit/mixed-columns {}]
      dup          [:admit/duplicate-stage {:name dup}]
      unknown      [:admit/unknown-dependency unknown]
      cycle        [:admit/dependency-cycle {:names cycle}])))

(defn ^{:stratum 2} plain-plan?
  "True when `plan` as a whole passes the value checks a request passes:
   plain data that reads back from its canonical EDN, no collection map
   keys, numbers in their one spelling, no keys or set elements mixing a
   ratio and a decimal or equal numbers of two types, no set whose
   vectors mix kinds in one position. A record, a mutable number or
   another spelling anywhere in it, its hashes and version included,
   fails. Equality with a rebuilt plan does not catch these: a record of
   hashes equals itself, and an AtomicLong of 1 equals 1."
  [plan]
  (and (plain-data? plan)
       (reads-back? plan)
       (not (collection-keyed? plan))
       (not (numbers-spelled-apart? plan))
       (not (numbers-unordered? plan))
       (not (columns-mixed? plan))))

(comment
  (request-problem {:request/key "k" :request/pipeline {:pipeline/name "p" :pipeline/stages []}}))
