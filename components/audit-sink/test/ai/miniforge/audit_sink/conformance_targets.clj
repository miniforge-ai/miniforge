;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.conformance-targets
  "Conformance targets for the fixture's own tests: the in-memory sink,
   one that caches its writes, and sinks broken in one way each."
  (:require
   [ai.miniforge.agent-environment.interface :as agent-environment]
   [ai.miniforge.audit-sink.entry :as entry]
   [ai.miniforge.audit-sink.interface :as sut]
   [ai.miniforge.audit-sink.interface.protocol :as audit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sink-id
  "The sink id the in-memory target keys its ledger checkpoint by. Any id
   works: each target has a ledger of its own."
  "conformance")

(def ^{:stratum 0} stand-in-digest
  "A digest for the stand-in sinks, which compute none. The fixture checks
   only that digests are non-empty strings, distinct per entry."
  "d")

(def ^{:stratum 0} thrown-message
  "What the throwing target's sink throws, so a test can find it in each
   check's detail."
  "sink down")

(defn ^{:stratum 0} with-linked-entry
  "`texts` with the entry the in-memory sink would write for `record` at
   `sequence`, linked to the entry before it."
  [texts sequence record]
  (let [previous (some-> (get texts (dec sequence)) entry/text-receipt :audit/digest)]
    (assoc texts sequence (entry/encode sequence previous record))))

(defn ^{:stratum 0} numbered-entry [digest-of [n record]]
  {:audit/sequence n
   :audit/digest (digest-of n)
   :audit/record record})

(defn ^{:stratum 0} in-range? [start end [n]]
  (and (<= start n) (or (nil? end) (< n end))))

(defn ^{:stratum 0} next-after
  "The number after the last of the entries in `held`."
  [held]
  (inc (count @held)))

(defn ^{:stratum 0} counter-from-1
  "Numbering that starts at 1 on each call of this fn, whatever is held."
  []
  (let [counter (atom 0)]
    (fn [_held] (swap! counter inc))))

(defn ^{:stratum 0} storage-for-opening
  "`kept` for the first opening; for each later one, a copy of it that no
   other opening sees."
  [kept openings]
  (if (= 1 (swap! openings inc)) kept (atom @kept)))

(defn ^{:stratum 0} caching-sink
  "`sink`, serving reads from the entries appended through it, once there
   are any."
  [sink]
  (let [cached (atom [])]
    (reify audit/AuditSink
      (append! [_ record]
        (let [receipt (audit/append! sink record)]
          (swap! cached conj (assoc receipt :audit/record record))
          receipt))
      (read-range [_ start end]
        (if (seq @cached) @cached (audit/read-range sink start end))))))

(defn ^{:stratum 0} endless-sink
  "`sink`, reading through the newest entry whatever end a range names."
  [sink]
  (reify audit/AuditSink
    (append! [_ record] (audit/append! sink record))
    (read-range [_ start _] (audit/read-range sink start nil))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} own-digest [n] (str stand-in-digest n))

(defn ^{:stratum 1} map-sink
  "A sink over the sorted map in `held` that reads back whatever the map
   holds, checking nothing. `next-sequence` numbers each append from what
   is held, and `digest-of` gives a sequence number's digest."
  [held next-sequence digest-of]
  (let [numbered (partial numbered-entry digest-of)]
    (reify audit/AuditSink
      (append! [_ record]
        (let [n (next-sequence held)]
          (swap! held assoc n record)
          (dissoc (numbered [n record]) :audit/record)))
      (read-range [_ start end]
        (into [] (comp (filter (partial in-range? start end)) (map numbered)) @held)))))

(def ^{:stratum 1} throwing-sink
  (reify audit/AuditSink
    (append! [_ _] (throw (ex-info thrown-message {})))
    (read-range [_ _ _] (throw (ex-info thrown-message {})))))

(defn ^{:stratum 1} memory-target
  "The in-memory sink as a conformance target. Its rewrite stores a
   well-formed entry, linked to the one before, as the sink would."
  []
  (let [entries (sut/memory-entries)
        ledger (agent-environment/memory-ledger)
        texts (:texts entries)]
    {:open (partial sut/chained-sink entries ledger sink-id)
     :rewrite! (partial swap! texts with-linked-entry)
     :delete! (partial swap! texts dissoc)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} throwing-target []
  {:open (constantly throwing-sink)
   :rewrite! (constantly nil)
   :delete! (constantly nil)})

(defn ^{:stratum 2} trusting-target
  "A target whose one sink reads back whatever it holds."
  []
  (let [held (atom (sorted-map))
        sink (map-sink held next-after own-digest)]
    {:open (constantly sink)
     :rewrite! (partial swap! held assoc)
     :delete! (partial swap! held dissoc)}))

(defn ^{:stratum 2} renumbering-target
  "A target whose entries last, but whose every opening numbers its
   appends from 1 again."
  []
  (let [held (atom (sorted-map))]
    {:open #(map-sink held (counter-from-1) own-digest)}))

(defn ^{:stratum 2} split-storage-target
  "A target whose first opening appends to storage that lasts, while each
   later opening appends to a copy of its own, which a restart loses."
  []
  (let [kept (atom (sorted-map))
        openings (atom 0)]
    {:open #(map-sink (storage-for-opening kept openings) next-after own-digest)}))

(defn ^{:stratum 2} one-digest-target
  "A target whose entries last, each given the same digest."
  []
  (let [held (atom (sorted-map))]
    {:open (partial map-sink held next-after (constantly stand-in-digest))}))

(defn ^{:stratum 2} caching-target
  "The in-memory target, each opening serving reads from what it appended
   itself, as a sink with a write cache might, until a restart."
  []
  (let [target (memory-target)]
    (assoc target :open (comp caching-sink (:open target)))))

(defn ^{:stratum 2} endless-target
  "The in-memory target, its sinks reading through the newest entry
   whatever end a range names."
  []
  (let [target (memory-target)]
    (assoc target :open (comp endless-sink (:open target)))))

(comment
  (audit/append! ((:open (memory-target))) {:event :start}))
