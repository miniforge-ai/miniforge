;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.entry
  "An audit entry's text. Entry n's text is the canonical EDN of its
   sequence number, its record and the digest of entry n-1. Texts are
   written with `*print-namespace-maps*` false, which the REPL binds true,
   so a text reads back the same in any thread. Pure."
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [clojure.edn :as edn])
  (:import
   [java.nio.charset StandardCharsets]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} first-sequence
  "The sequence number of a chain's first entry."
  1)

(def ^{:stratum 0} entry-keys
  "The keys an entry holds, and no others."
  #{:audit/sequence :audit/previous :audit/record})

(defn- ^{:stratum 0} parse-instant [s] (Instant/parse s))

(defn ^{:stratum 0} encode
  "The text of entry `sequence`, holding `record` and `previous`, the
   digest of the entry before it (nil for the first)."
  [sequence previous record]
  (binding [*print-namespace-maps* false]
    (content-hash/canonical-edn
     {:audit/sequence sequence :audit/previous previous :audit/record record})))

(defn ^{:stratum 0} digest
  "The SHA-256 hex digest of entry `m`'s text."
  [m]
  (binding [*print-namespace-maps* false]
    (content-hash/content-hash m)))

(defn ^{:stratum 0} utf8-lossless?
  "True when `text` writes to UTF-8 unchanged. A lone surrogate writes as
   `?`, so two texts would share one digest."
  [text]
  (.canEncode (.newEncoder StandardCharsets/UTF_8) ^CharSequence text))

(defn ^{:stratum 0} canonical?
  "True when `text` is exactly how `encode` writes `m`."
  [m text]
  (= text (binding [*print-namespace-maps* false]
            (content-hash/canonical-edn m))))

(defn- ^{:stratum 0} stack-overflow?
  "Whether `t`, a thrown value, is a StackOverflowError. Matched by class
   name: Babashka 1.12.215, the declared minimum, cannot resolve the
   class symbol, so a catch clause naming it stops the namespace loading."
  [t]
  (= "java.lang.StackOverflowError" (.getName ^Class (class t))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} receipt
  [m]
  {:audit/sequence (:audit/sequence m) :audit/digest (digest m)})

(defn ^{:stratum 1} first-text
  "The text of a first entry holding `record`, or nil when `record` cannot
   be written. A caller's record becomes text here. Writing throws on an
   instant of a type EDN cannot carry, on two keys that write as one
   instant (`content-hash/canonical-edn`), and overflows the stack on a
   deep enough nesting."
  [record]
  (try
    (encode first-sequence nil record)
    (catch Exception _ nil)
    (catch Throwable t
      (when-not (stack-overflow? t)
        (throw t)))))

(defn ^{:stratum 1} decode
  "The entry `text` holds, or nil unless it is one: a map of `entry-keys`
   whose record is a map, written exactly as `encode` writes it, in text
   UTF-8 carries unchanged. `#inst` reads back as an Instant. Stored text
   becomes data here: whatever
   reading it throws, a deep nesting's stack overflow included, means it
   is not an entry."
  [text]
  (try
    (let [m (edn/read-string {:readers {'inst parse-instant}} text)]
      (when (and (map? m)
                 (= entry-keys (set (keys m)))
                 (map? (:audit/record m))
                 (canonical? m text)
                 (utf8-lossless? text))
        m))
    (catch Exception _ nil)
    (catch Throwable t
      (when-not (stack-overflow? t)
        (throw t)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} text-receipt
  [text]
  (receipt (decode text)))

(defn ^{:stratum 2} round-trips?
  "True when `record` is a map an entry gives back equal."
  [record]
  (and (map? record)
       (= record (some-> (first-text record) decode :audit/record))))

(comment
  (decode (encode first-sequence nil {:event :start}))
  (round-trips? {:at #inst "2026-12-10T00:00:00Z"}))
