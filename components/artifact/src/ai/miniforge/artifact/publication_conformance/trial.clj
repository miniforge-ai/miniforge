;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-conformance.trial
  "What the publication storage checks store, and how they judge a
   storage's answers. No detail holds a record or an anomaly."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
   [ai.miniforge.artifact.publication-codec :as codec]
   [ai.miniforge.conformance.interface :as conformance])
  (:import
   [java.util Arrays]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused
  "What `:write-as-other!` returns when the target refused the write."
  :access/refused)

(def ^{:stratum 0} creators
  "How many callers race to store a record under one id."
  8)

(def ^{:stratum 0} race-timeout-ms
  "How long the callers of the race may take together."
  60000)

(defn ^{:stratum 0} record
  "Record `n`: each byte value once, from `n` on."
  ^bytes [n]
  (byte-array (map #(unchecked-byte (+ n %)) (range 256))))

(defn ^{:stratum 0} largest-record
  "A record of the most bytes miniforge stores."
  ^bytes []
  (let [bytes (byte-array codec/maximum-bytes)]
    (Arrays/fill bytes (byte 1))
    bytes))

(defn ^{:stratum 0} same?
  "Whether `x` is a byte array with the bytes of `record`."
  [^bytes record x]
  (and (bytes? x) (Arrays/equals record ^bytes x)))

(defn ^{:stratum 0} outcome
  "What `answer` was: `:created`, `:exists`, `:nothing`, `:bytes`, `:ids`,
   `:anomaly`, or `:other`."
  [answer]
  (cond
    (nil? answer) :nothing
    (anomaly/anomaly? answer) :anomaly
    (bytes? answer) :bytes
    (vector? answer) :ids
    :else (get #{:created :exists} answer :other)))

(defn ^{:stratum 0} times-listed
  "How often `storage` lists each of `ids`, or nil when it lists nothing."
  [storage ids]
  (let [listed (storage/record-ids storage)]
    (when (vector? listed)
      (mapv #(get (frequencies listed) % 0) ids))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} one-winner
  "How the racing callers must be answered: one `:created`, the rest
   `:exists`."
  (frequencies (cons :created (repeat (dec creators) :exists))))

(defn ^{:stratum 1} create-from-copy!
  "The outcome of storing a copy of `record` under `id`. The copy is then
   zeroed, so a storage that keeps the array it is given shows it."
  [storage [id record]]
  (let [given (aclone ^bytes record)
        answer (storage/create-record! storage id given)]
    (Arrays/fill given (byte 0))
    (outcome answer)))

(defn ^{:stratum 1} read-and-clear!
  "Whether `storage` reads `record` under `id`. A matching read is then
   zeroed, so a storage that hands out the array it keeps shows it."
  [storage [id record]]
  (let [read (storage/read-record storage id)
        matches? (same? record read)]
    (when matches? (Arrays/fill ^bytes read (byte 0)))
    matches?))

(defn ^{:stratum 1} reads?
  "Whether each of `storages` reads `record` under `id`."
  [storages id record]
  (mapv #(same? record (storage/read-record % id)) storages))

(defn ^{:stratum 1} holding
  "What `storage` answers about record 1, stored under `id`: whether it
   reads it, how often it lists it, its answer to storing record 2 there,
   and whether it still reads record 1."
  [storage id]
  (let [read? (same? (record 1) (storage/read-record storage id))
        listed (times-listed storage [id])
        rewrite (outcome (storage/create-record! storage id (record 2)))
        kept? (same? (record 1) (storage/read-record storage id))]
    [read? listed rewrite kept?]))

(defn ^{:stratum 1} cut-off-answers
  "What `storage`, cut off, answers to reading and listing, to storing again
   under `id`, and to storing under a new id."
  [storage id]
  (mapv outcome [(storage/read-record storage id)
                 (storage/record-ids storage)
                 (storage/create-record! storage id (record 1))
                 (storage/create-record! storage (random-uuid) (record 1))]))

(defn- ^{:stratum 1} creator
  "A caller that stores record `n` under `id` over `storage`, answering
   `[record outcome]`."
  [id n storage]
  (let [mine (record n)]
    (fn [] [mine (outcome (storage/create-record! storage id mine))])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} race
  "Every creator stores a record of its own under `id` at once, over each
   of `storages` in turn. `[record outcome]` for each, nil for one that did
   not answer in time."
  [storages id]
  (conformance/at-once (map (partial creator id) (range creators) (cycle storages)) race-timeout-ms))

(comment
  (outcome :created))
